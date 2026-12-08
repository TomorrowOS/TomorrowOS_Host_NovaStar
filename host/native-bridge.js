// The only door between the host page and the Android app.
//
// Android injects a Java object named TomorrowOSNative into every frame of the
// WebView, including the application iframe. The object only answers calls that
// carry a secret token. The token is written into this page by the app, is read
// once here, and is kept in a closure, so a page from another origin cannot
// learn it.
(function (root) {
  const RT = root.TomorrowOSRuntime || (root.TomorrowOSRuntime = {});
  const bridge = root.TomorrowOSNative;
  const token = String(root.__tosNativeToken || "");
  try { delete root.__tosNativeToken; } catch { root.__tosNativeToken = undefined; }

  const pending = new Map();
  const eventListeners = new Map();
  let nextId = 1;

  function available() {
    return !!(bridge && typeof bridge.call === "function" && token);
  }

  function toError(payload) {
    const data = payload && typeof payload === "object" ? payload : { message: String(payload || "") };
    const err = new Error(data.message || "Native call failed");
    if (data.code) err.code = data.code;
    return err;
  }

  function parse(json) {
    if (json == null || json === "") return null;
    try { return JSON.parse(json); } catch { return null; }
  }

  // Asynchronous call. onProgress receives intermediate data (download progress).
  function call(method, args, onProgress) {
    return new Promise((resolve, reject) => {
      if (!available()) {
        reject(new Error("The Android host is not available"));
        return;
      }
      const id = nextId;
      nextId += 1;
      pending.set(id, { resolve, reject, onProgress });
      try {
        bridge.call(token, id, String(method), JSON.stringify(args == null ? {} : args));
      } catch (err) {
        pending.delete(id);
        reject(err);
      }
    });
  }

  // Synchronous call, for the few host methods the runtime reads straight away.
  function callSync(method, args) {
    if (!available() || typeof bridge.callSync !== "function") {
      throw new Error("The Android host is not available");
    }
    const reply = parse(bridge.callSync(token, String(method), JSON.stringify(args == null ? {} : args)));
    if (!reply || typeof reply !== "object") throw new Error("Native call returned nothing");
    if (reply.ok !== true) throw toError(reply.error);
    return reply.value;
  }

  function on(name, listener) {
    let set = eventListeners.get(name);
    if (!set) {
      set = new Set();
      eventListeners.set(name, set);
    }
    set.add(listener);
    return () => set.delete(listener);
  }

  // Called by the app through evaluateJavascript. Nothing here is trusted data
  // from a web page: only the app can reach these functions' results.
  root.__tosNative = {
    resolve(id, ok, json) {
      const entry = pending.get(id);
      if (!entry) return;
      pending.delete(id);
      const value = parse(json);
      if (ok) entry.resolve(value);
      else entry.reject(toError(value));
    },
    progress(id, json) {
      const entry = pending.get(id);
      if (!entry || typeof entry.onProgress !== "function") return;
      try { entry.onProgress(parse(json)); } catch { /* progress is best effort */ }
    },
    emit(name, json) {
      const set = eventListeners.get(name);
      if (!set) return;
      const data = parse(json);
      set.forEach((listener) => {
        try { listener(data); } catch { /* listeners belong to the runtime */ }
      });
    }
  };

  RT.native = { available, call, callSync, on };
})(window);
