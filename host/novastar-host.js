// NovaStar (Android) implementation of the shared TomorrowOS host interface.
// The runtime calls these methods and never calls Android itself. Everything
// that needs the device goes through RT.native (see native-bridge.js).
//
// Paths are virtual and match the Tizen host: downloads/tomorrowos/...
// The Android app maps them to its private storage and checks them again, so a
// mistake here cannot leave the TomorrowOS folder.
(function (root) {
  const RT = root.TomorrowOSRuntime || (root.TomorrowOSRuntime = {});
  const native = RT.native;

  const BASE_ROOT = "downloads/tomorrowos";
  const GUEST_ROOT = `${BASE_ROOT}/guest`;
  const APPS_ROOT = `${BASE_ROOT}/apps`;
  const STAGING_ROOT = `${APPS_ROOT}/staging`;
  const RUNTIME_ROOT = `${BASE_ROOT}/host-runtime`;
  const READ_LIMIT = 8 * 1024 * 1024;
  const STALL_MS = 120000;

  const playbackListeners = new Set();
  const keyListeners = new Set();
  let playbackAttached = false;
  let keysAttached = false;
  let downloadChain = Promise.resolve();
  let activeGuestTag = null;
  let tagCounter = 0;

  function callEach(listeners, data) {
    listeners.forEach((listener) => {
      try { listener(data); } catch { /* listeners belong to the runtime */ }
    });
  }

  function newTag(prefix) {
    tagCounter += 1;
    return `${prefix}_${Date.now()}_${tagCounter}`;
  }

  // ---------------------------------------------------------------- device

  let cachedCaps = null;

  function nativeCaps() {
    if (cachedCaps) return cachedCaps;
    let caps = null;
    try { caps = native.callSync("device.caps"); } catch { caps = null; }
    cachedCaps = caps && typeof caps === "object" ? caps : {};
    return cachedCaps;
  }

  function getInfo() {
    let info = null;
    try { info = native.callSync("device.info"); } catch { info = null; }
    const value = info && typeof info === "object" ? info : {};
    return {
      uptimeSec: Number.isFinite(Number(value.uptimeSec)) ? Number(value.uptimeSec) : null,
      deviceId: value.deviceId || null,
      model: value.model || null,
      realModel: value.realModel || null,
      firmware: value.firmware || null,
      serialNumber: value.serialNumber || null,
      platform: "android",
      system: value.system || "Android"
    };
  }

  function getCapabilities() {
    const caps = nativeCaps();
    return {
      platform: "android",
      reboot: caps.reboot === true,
      captureScreen: caps.captureScreen === true,
      panelMute: caps.panelMute === true,
      // Firmware update is not part of this host.
      firmwareUpdate: false,
      playback: caps.playback === true,
      download: caps.download === true,
      files: caps.files === true,
      archive: caps.archive === true,
      remoteKeys: true
    };
  }

  async function reboot() {
    await native.call("device.reboot");
    return { ok: true };
  }

  async function captureScreen() {
    const result = await native.call("device.screenshot");
    if (!result || !result.dataBase64) throw new Error("Screenshot returned an empty file");
    return {
      mimeType: result.mimeType || "image/jpeg",
      dataBase64: result.dataBase64,
      capturedAt: new Date().toISOString()
    };
  }

  function setPanelMute(muted) {
    if (typeof muted !== "boolean") throw new Error("muted must be true or false");
    native.callSync("panel.setMute", { muted });
    return { muted };
  }

  // The power schedule is kept in this page, as on Tizen. The app only has to
  // switch the screen off and on.
  const POWER_SCHEDULE_KEY = "tomorrowos.runtime.powerSchedule";
  let powerTimer = null;

  function minutesOfDay(value) {
    const match = /^(\d{2}):(\d{2})$/.exec(typeof value === "string" ? value : "");
    if (!match) return null;
    const hours = Number(match[1]);
    const minutes = Number(match[2]);
    if (hours > 23 || minutes > 59) return null;
    return hours * 60 + minutes;
  }

  function screenShouldBeOn(schedule, now) {
    const on = minutesOfDay(schedule.turnOnAt);
    const off = minutesOfDay(schedule.turnOffAt);
    const current = now.getHours() * 60 + now.getMinutes();
    if (on < off) return current >= on && current < off;
    return current >= on || current < off;
  }

  function readPowerSchedule() {
    try {
      const parsed = JSON.parse(root.localStorage.getItem(POWER_SCHEDULE_KEY) || "null");
      if (!parsed?.turnOnAt || !parsed?.turnOffAt) return null;
      return parsed;
    } catch {
      return null;
    }
  }

  function applyPowerSchedule(reason) {
    const schedule = readPowerSchedule();
    if (!schedule) {
      setPanelMute(false);
      return { onOffTimer: null, muted: false, reason };
    }
    const muted = !screenShouldBeOn(schedule, new Date());
    setPanelMute(muted);
    return { onOffTimer: schedule, muted, reason };
  }

  function setPowerSchedule(args) {
    const clear = !args || args.clear === true || (!args.turnOnAt && !args.turnOffAt);
    if (powerTimer) clearInterval(powerTimer);
    powerTimer = null;
    if (clear) {
      root.localStorage.removeItem(POWER_SCHEDULE_KEY);
      return applyPowerSchedule("clear");
    }
    if (minutesOfDay(args.turnOnAt) == null || minutesOfDay(args.turnOffAt) == null) {
      throw new Error("Power schedule requires turnOnAt and turnOffAt as HH:mm");
    }
    if (args.turnOnAt === args.turnOffAt) {
      throw new Error("Power schedule on and off times must be different");
    }
    const schedule = { turnOnAt: args.turnOnAt, turnOffAt: args.turnOffAt };
    root.localStorage.setItem(POWER_SCHEDULE_KEY, JSON.stringify(schedule));
    const applied = applyPowerSchedule("set");
    powerTimer = setInterval(() => {
      try { applyPowerSchedule("tick"); } catch { /* the app can disappear */ }
    }, 30000);
    return applied;
  }

  // The mute is only an overlay in this app, so it is gone after a restart. The
  // shell re-applies the saved schedule (or unmutes) before any application starts.
  function restorePowerSchedule() {
    if (nativeCaps().panelMute !== true) return null;
    const schedule = readPowerSchedule();
    try {
      return schedule ? setPowerSchedule(schedule) : applyPowerSchedule("restore");
    } catch {
      return null;
    }
  }

  // -------------------------------------------------------------- playback

  function setVideoLayerVisible(visible) {
    root.document?.documentElement?.classList?.toggle("tomorrowos-video-active", visible);
  }

  function playbackState() {
    try {
      const state = native.callSync("player.state");
      return {
        available: state?.available !== false,
        state: state?.state || "NONE"
      };
    } catch {
      return { available: false, state: "NONE" };
    }
  }

  async function play(args) {
    const url = typeof args?.url === "string" ? args.url.trim() : "";
    if (!/^https?:\/\//i.test(url) && !/^file:/i.test(url)) {
      throw new Error("Video URL must be an http(s) or file URL");
    }
    if (nativeCaps().playback !== true) throw new Error("Video playback is not available on this device");
    const seekMs = Math.max(0, Number(args.seekMs) || 0);
    const rotationDeg = [0, 90, 180, 270].includes(Number(args.rotationDeg)) ? Number(args.rotationDeg) : 0;
    setVideoLayerVisible(true);
    try {
      const result = await native.call("player.play", { url, seekMs, rotationDeg });
      return { ok: true, state: result?.state || "PLAYING", url };
    } catch (err) {
      // The previous clip, if any, is still on screen when a new one fails.
      if (playbackState().state === "NONE") setVideoLayerVisible(false);
      throw err;
    }
  }

  async function stop() {
    try { await native.call("player.stop"); } finally { setVideoLayerVisible(false); }
    return { ok: true, state: "NONE" };
  }

  function onPlayback(listener) {
    playbackListeners.add(listener);
    if (!playbackAttached) {
      playbackAttached = true;
      native.on("playback", (data) => callEach(playbackListeners, data));
    }
    return () => playbackListeners.delete(listener);
  }

  // ------------------------------------------------------ guest file access

  function safeGuestPath(input) {
    const raw = String(input || "").trim().replace(/\\/g, "/");
    if (!raw || raw.includes("..")) throw new Error("File path is not allowed");
    const relative = raw.replace(/^\/+/, "");
    const full = relative.startsWith(`${GUEST_ROOT}/`) || relative === GUEST_ROOT
      ? relative
      : `${GUEST_ROOT}/${relative}`;
    if (full !== GUEST_ROOT && !full.startsWith(`${GUEST_ROOT}/`)) {
      throw new Error("File path is not allowed");
    }
    return full;
  }

  // Accepts a guest-relative path, a downloads/ virtual path, or the URL the
  // host returned earlier for a guest file.
  function guestPathFromInput(input) {
    let raw = String(input || "").trim();
    if (/^(file|https?):/i.test(raw)) {
      try {
        raw = decodeURIComponent(new URL(raw).pathname);
      } catch {
        raw = raw.replace(/^[a-z]+:\/+[^/]*/i, "");
      }
    }
    raw = raw.replace(/\\/g, "/");
    const marker = "/tomorrowos/guest";
    const lower = raw.toLowerCase();
    const index = lower.indexOf(marker);
    if (index >= 0 && !lower.startsWith(GUEST_ROOT)) {
      raw = `${GUEST_ROOT}${raw.slice(index + marker.length)}`;
    } else if (/^\/files\/guest(\/|$)/i.test(raw)) {
      // URL path served by the app: /files/guest/<name>
      raw = `${GUEST_ROOT}${raw.slice("/files/guest".length)}`;
    }
    return safeGuestPath(raw.replace(/\/+$/, "") || GUEST_ROOT);
  }

  function cleanSegment(value) {
    return String(value || "").replace(/[^\w.\-]/g, "_").replace(/^\.+/, "").slice(0, 120);
  }

  function fileNameFromUrl(url) {
    let base = "file";
    try {
      base = decodeURIComponent(new URL(url).pathname.split("/").pop() || "file");
    } catch { /* keep fallback */ }
    return cleanSegment(base) || "file";
  }

  function downloadGuestFile(args, onProgress) {
    const url = typeof args?.url === "string" ? args.url.trim() : "";
    if (!/^https?:\/\//i.test(url)) throw new Error("Download URL must be http(s)");
    const fileName = cleanSegment(args.fileName) || fileNameFromUrl(url);
    const run = downloadChain.then(async () => {
      const tag = newTag("guest");
      activeGuestTag = tag;
      try {
        const result = await native.call(
          "net.download",
          { tag, url, dir: GUEST_ROOT, fileName, stallMs: STALL_MS },
          (progress) => {
            if (typeof onProgress === "function") {
              onProgress({ url, receivedSize: Number(progress?.receivedSize) || 0, totalSize: Number(progress?.totalSize) || 0 });
            }
          }
        );
        return {
          path: result.path,
          fullPath: result.url || result.path,
          fileUrl: result.url,
          fileName: String(result.path || fileName).split("/").pop()
        };
      } finally {
        if (activeGuestTag === tag) activeGuestTag = null;
      }
    });
    downloadChain = run.catch(() => {});
    return run;
  }

  function cancelGuestDownload() {
    if (activeGuestTag) {
      const tag = activeGuestTag;
      activeGuestTag = null;
      native.call("net.cancel", { tag }).catch(() => {});
    }
    return { ok: true };
  }

  async function statGuestFile(args) {
    const path = guestPathFromInput(args?.path);
    const stat = await native.call("fs.stat", { path });
    if (!stat?.exists) return { path, exists: false };
    return {
      path,
      exists: true,
      isDirectory: !!stat.isDirectory,
      size: Number(stat.size) || 0,
      fileUrl: stat.url || null
    };
  }

  async function extractGuestArchive(args) {
    const source = guestPathFromInput(args?.path);
    const folder = String(args?.folder || "")
      .split("/")
      .map(cleanSegment)
      .filter(Boolean)
      .join("/") || `archive_${Date.now()}`;
    const target = safeGuestPath(folder);
    const entry = String(args?.entry || "index.html").replace(/\\/g, "/").replace(/^\/+/, "");
    if (!entry || entry.includes("..")) throw new Error("Entry path is not allowed");

    await native.call("fs.ensureDir", { path: target });
    await native.call("fs.extract", { archive: source, target });

    let entryPath = `${target}/${entry}`;
    const direct = await native.call("fs.stat", { path: entryPath });
    if (!direct?.exists || direct.isDirectory) {
      entryPath = await native.call("fs.findFile", { root: target, name: entry.split("/").pop(), depth: 4 });
    }
    if (!entryPath) throw new Error("Entry file was not found in the archive");
    const entryUrl = await native.call("fs.toUrl", { path: entryPath });
    return { rootPath: target, entryPath, entryUrl };
  }

  async function readGuestFile(args) {
    const path = guestPathFromInput(args?.path);
    const stat = await native.call("fs.stat", { path });
    if (!stat?.exists || stat.isDirectory) throw new Error("File was not found");
    if ((Number(stat.size) || 0) > READ_LIMIT) throw new Error("File is too large to read through the SDK");
    const result = await native.call("fs.readBase64", { path });
    return { path, dataBase64: result?.dataBase64 || "" };
  }

  async function writeGuestFile(args) {
    const path = guestPathFromInput(args?.path);
    if (path === GUEST_ROOT) throw new Error("File path is not allowed");
    const text = args?.text == null ? "" : String(args.text);
    if (text.length > READ_LIMIT) throw new Error("File is too large to write through the SDK");
    const name = path.split("/").pop();
    if (!name) throw new Error("File path is not allowed");
    const result = await native.call("fs.writeText", { path, text });
    return { path, fileUrl: result?.url || null };
  }

  async function removeGuestFile(args) {
    const path = guestPathFromInput(args?.path);
    if (path === GUEST_ROOT) throw new Error("File path is not allowed");
    const result = await native.call("fs.remove", { path });
    return { ok: true, removed: result?.removed === true };
  }

  // Keys that reach the page (USB keyboard, or a remote on other NovaStar
  // models) are forwarded to the application while it is on screen.
  function registerGuestInput(onKey) {
    if (!root.__tomorrowOsGuestKeys) {
      root.__tomorrowOsGuestKeys = true;
      root.addEventListener("keydown", (event) => {
        if (root.document?.documentElement?.dataset?.runtime !== "external") return;
        onKey({ key: event.key || "", keyCode: event.keyCode || 0 });
      }, true);
    }
    return { registered: [] };
  }

  // -------------------------------------------------- application install

  async function ensureDir(path) {
    await native.call("fs.ensureDir", { path });
  }

  async function pathExists(path) {
    if (!path) return false;
    try {
      const stat = await native.call("fs.stat", { path });
      return stat?.exists === true;
    } catch {
      return false;
    }
  }

  async function removeTree(path) {
    if (!path) return;
    try { await native.call("fs.remove", { path }); } catch { /* best effort */ }
  }

  async function resolveEntryFile(rootPath, entry) {
    const direct = `${rootPath}/${entry}`.replace(/\/+/g, "/");
    const stat = await native.call("fs.stat", { path: direct }).catch(() => null);
    if (stat?.exists && !stat.isDirectory) return direct;
    const baseName = String(entry).split("/").pop();
    return (await native.call("fs.findFile", { root: rootPath, name: baseName, depth: 4 }).catch(() => null)) || null;
  }

  function uncachedPackageUrl(url, token) {
    const next = new URL(url);
    next.searchParams.set("tomorrowos", String(token || Date.now()));
    return next.href;
  }

  // Downloads a package into staging and unpacks it into versionRoot.
  async function fetchAndExtract(packageUrl, fileName, versionRoot, onPercent) {
    const tag = newTag("pkg");
    const downloaded = await native.call(
      "net.download",
      { tag, url: packageUrl, dir: STAGING_ROOT, fileName, stallMs: STALL_MS },
      (progress) => {
        const total = Number(progress?.totalSize) || 0;
        if (total > 0 && typeof onPercent === "function") {
          onPercent(Math.floor(((Number(progress?.receivedSize) || 0) / total) * 100));
        }
      }
    );
    try {
      await native.call("fs.extract", { archive: downloaded.path, target: versionRoot });
    } finally {
      await removeTree(downloaded.path);
    }
  }

  async function install(manifest, options) {
    const onStatus = options.onStatus || function () {};
    await ensureDir(APPS_ROOT);
    await ensureDir(STAGING_ROOT);

    const sourceHash = RT.hashString(options.sourceUrl);
    const appSegment = `${RT.safeSegment(manifest.appId, "app")}_${sourceHash}`;
    const versionSegment = RT.safeSegment(manifest.version, "version");
    const versionRoot = `${APPS_ROOT}/${appSegment}/versions/${versionSegment}`;

    await removeTree(versionRoot);
    await ensureDir(`${APPS_ROOT}/${appSegment}/versions`);
    await ensureDir(versionRoot);

    const fileName = `pkg_${sourceHash}_${Date.now()}.zip`;
    const packageUrl = RT.uncachedUrl(manifest.packageUrl, manifest.version);
    await fetchAndExtract(packageUrl, fileName, versionRoot, (percent) => {
      onStatus(`Downloading ${manifest.appId} ${manifest.version}… ${percent}%`);
    }).catch(async (err) => {
      await removeTree(versionRoot);
      throw err;
    });

    onStatus("Validating the application package…");
    const entryPath = await resolveEntryFile(versionRoot, manifest.entry);
    if (!entryPath) {
      await removeTree(versionRoot);
      throw new Error(`Package does not contain ${manifest.entry}`);
    }
    const entryUrl = await native.call("fs.toUrl", { path: entryPath });

    const record = {
      appId: manifest.appId,
      version: manifest.version,
      packageUrl: manifest.packageUrl,
      entry: manifest.entry,
      rootPath: versionRoot,
      entryPath,
      entryUrl,
      installedAt: new Date().toISOString()
    };

    const obsolete = RT.commitInstalledApp(options.sourceUrl, record);
    if (obsolete?.rootPath && obsolete.rootPath !== record.rootPath) {
      await removeTree(obsolete.rootPath);
    }
    return record;
  }

  function runtimePackageRoot(bootstrapPath, versionRoot) {
    const normalized = String(bootstrapPath || "").replace(/\\/g, "/");
    const marker = "/runtime/bootstrap.js";
    const index = normalized.toLowerCase().lastIndexOf(marker);
    return index >= 0 ? normalized.slice(0, index) : versionRoot;
  }

  // The host installs the shared runtime before the runtime's own updater exists.
  async function installRuntimePackage(manifest, onStatus, previousRoot) {
    const status = typeof onStatus === "function" ? onStatus : function () {};
    await ensureDir(RUNTIME_ROOT);
    await ensureDir(`${RUNTIME_ROOT}/versions`);
    await ensureDir(STAGING_ROOT);

    const versionSegment = String(manifest.version || "version").replace(/[^A-Za-z0-9._-]/g, "_").slice(0, 80) || "version";
    const versionRoot = `${RUNTIME_ROOT}/versions/${versionSegment}`;
    await removeTree(versionRoot);
    await ensureDir(versionRoot);

    const fileName = `runtime_${Date.now()}.zip`;
    await fetchAndExtract(uncachedPackageUrl(manifest.packageUrl, manifest.version), fileName, versionRoot, (percent) => {
      status(`Downloading runtime ${manifest.version}… ${percent}%`);
    }).catch(async (err) => {
      await removeTree(versionRoot);
      throw err;
    });

    status("Validating the runtime package…");
    const bootstrapPath = await resolveEntryFile(versionRoot, "runtime/bootstrap.js");
    if (!bootstrapPath) {
      await removeTree(versionRoot);
      throw new Error("Runtime package does not contain runtime/bootstrap.js");
    }
    const packageRoot = runtimePackageRoot(bootstrapPath, versionRoot);
    let rootUrl = await native.call("fs.toUrl", { path: packageRoot });
    if (rootUrl && !rootUrl.endsWith("/")) rootUrl += "/";
    if (previousRoot && previousRoot !== packageRoot && previousRoot !== versionRoot) {
      await removeTree(previousRoot);
    }
    return { version: manifest.version, rootPath: versionRoot, bootstrapPath, rootUrl };
  }

  function createAppPlatform() {
    return {
      readSlot: RT.readSourceSlot,
      entryExists(record) {
        return pathExists(record?.entryPath);
      },
      install,
      discard(record) {
        return removeTree(record?.rootPath);
      }
    };
  }

  RT.guestPathFromInput = guestPathFromInput;
  RT.safeGuestPath = safeGuestPath;
  RT.installRuntimePackage = installRuntimePackage;
  RT.runtimePathExists = pathExists;
  RT.removeRuntimeTree = removeTree;

  root.TomorrowOSHost = {
    id: "novastar",
    getInfo,
    getCapabilities,
    reboot,
    captureScreen,
    setPanelMute,
    setPowerSchedule,
    restorePowerSchedule,
    play,
    stop,
    getPlaybackState: playbackState,
    onPlayback,
    downloadFile: downloadGuestFile,
    cancelDownload: cancelGuestDownload,
    statFile: statGuestFile,
    extractArchive: extractGuestArchive,
    readFile: readGuestFile,
    writeFile: writeGuestFile,
    removeFile: removeGuestFile,
    onRemoteKey(listener) {
      keyListeners.add(listener);
      if (!keysAttached) {
        keysAttached = true;
        registerGuestInput((data) => callEach(keyListeners, data));
      }
      return () => keyListeners.delete(listener);
    },
    createAppPlatform,
    openBuiltin() { root.location.replace("builtin/index.html"); }
  };
})(window);
