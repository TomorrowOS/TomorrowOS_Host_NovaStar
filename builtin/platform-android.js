// Android 11 platform layer of the built-in player.
//
// The Tizen built-in app calls tizen.* and webapis.* at about 25 places. This
// file is the Android replacement for those calls. It only talks to the host
// (window.TomorrowOSHost) and to the native bridge (TomorrowOSRuntime.native);
// the Android app does the real work.
//
//   AndroidPlatform.device   info, capabilities, reboot, screenshot, panel mute
//   AndroidPlatform.fs       folders, files, archives, file URLs
//   AndroidPlatform.net      downloads
//   AndroidPlatform.avplay   video players with the AVPlay calls that main.js uses
//
// The video players are the one place where main.js keeps its Tizen shape: it
// switches between two players slot by slot and keeps the last frame on screen
// while the next clip starts. Here the two "players" are small objects that start
// the clip through host.play(). The app's VideoLayer does the real seamless swap.
(function (root) {
  "use strict";

  const RT = root.TomorrowOSRuntime || {};
  const native = RT.native;
  const host = root.TomorrowOSHost;

  const BASE_ROOT = "downloads/tomorrowos";
  const MEDIA_DIR = `${BASE_ROOT}/current/media`;
  const WIDGET_ROOT = `${BASE_ROOT}/current/widgets`;
  const STALL_MS = 120000;

  // These folders belong to the guest origin (see HostPaths.kt). Everything else
  // in the TomorrowOS folder that the built-in player uses is read by the host page.
  const GUEST_TOP_DIRS = ["apps", "guest"];

  function hostOrigin() {
    return root.location.origin;
  }

  function guestOrigin() {
    return `${root.location.protocol}//guest.${root.location.host}`;
  }

  /** Path below downloads/tomorrowos, or null when the path is not a TomorrowOS path. */
  function relativeToBase(path) {
    const value = String(path || "").trim().replace(/\\/g, "/").replace(/^\/+/, "");
    if (value === BASE_ROOT) return "";
    if (value.startsWith(`${BASE_ROOT}/`)) return value.slice(BASE_ROOT.length + 1);
    return null;
  }

  /**
   * Address the page can load for a stored path. It follows HostPaths.toUrl:
   * widgets and installed apps come from the guest origin, media from the host origin.
   */
  function fileUri(localPath) {
    const value = String(localPath || "");
    if (/^(file|https?|blob|data):/i.test(value)) return value;
    const relative = relativeToBase(value);
    if (relative == null) return value;
    const segments = relative.split("/").filter(Boolean);
    const guest = GUEST_TOP_DIRS.includes(segments[0]) ||
      (segments[0] === "current" && segments[1] === "widgets");
    const origin = guest ? guestOrigin() : hostOrigin();
    return `${origin}/files/${segments.map(encodeURIComponent).join("/")}`;
  }

  /** Stored path for an address made by fileUri, or null for any other address. */
  function pathFromUri(uri) {
    const value = String(uri || "");
    for (const origin of [hostOrigin(), guestOrigin()]) {
      const prefix = `${origin}/files/`;
      if (!value.startsWith(prefix)) continue;
      try {
        const relative = value.slice(prefix.length).split(/[?#]/)[0]
          .split("/").map(decodeURIComponent).join("/");
        return `${BASE_ROOT}/${relative}`;
      } catch (_) {
        return null;
      }
    }
    return null;
  }

  function available() {
    return !!(native && typeof native.available === "function" && native.available());
  }

  // ---------------------------------------------------------------- device

  const device = {
    isAndroidHost() {
      return !!host && host.id === "novastar";
    },

    info() {
      return host?.getInfo ? host.getInfo() : {};
    },

    capabilities() {
      return host?.getCapabilities ? host.getCapabilities() : {};
    },

    reboot() {
      return host.reboot();
    },

    captureScreen() {
      return host.captureScreen();
    },

    setPanelMute(muted) {
      return host.setPanelMute(!!muted);
    }
  };

  // -------------------------------------------------------------------- fs

  const fs = {
    mediaDir: MEDIA_DIR,
    widgetRoot: WIDGET_ROOT,

    async ensureDir(path) {
      await native.call("fs.ensureDir", { path });
    },

    async exists(path) {
      if (typeof path !== "string" || !path.trim()) return false;
      if (!available()) return true;
      try {
        const stat = await native.call("fs.stat", { path });
        return stat?.exists === true;
      } catch (_) {
        return false;
      }
    },

    async stat(path) {
      const stat = await native.call("fs.stat", { path });
      return {
        exists: stat?.exists === true,
        isDirectory: stat?.isDirectory === true,
        size: Number(stat?.size) || 0
      };
    },

    findFile(rootPath, name, depth) {
      return native.call("fs.findFile", { root: rootPath, name, depth })
        .then((found) => found || null)
        .catch(() => null);
    },

    async toUrl(path) {
      try {
        return await native.call("fs.toUrl", { path });
      } catch (_) {
        return fileUri(path);
      }
    },

    async extract(archivePath, targetDir) {
      await native.call("fs.extract", { archive: archivePath, target: targetDir });
      return targetDir;
    }
  };

  // ------------------------------------------------------------------- net

  const activeTags = new Set();
  let tagCounter = 0;

  const net = {
    /** Downloads into the media folder. Resolves with the stored (virtual) path. */
    async download(url, fileName, onProgress) {
      tagCounter += 1;
      const tag = `builtin_${Date.now()}_${tagCounter}`;
      activeTags.add(tag);
      try {
        const result = await native.call(
          "net.download",
          { tag, url, dir: MEDIA_DIR, fileName, stallMs: STALL_MS },
          (progress) => {
            if (typeof onProgress === "function") {
              onProgress(Number(progress?.receivedSize) || 0, Number(progress?.totalSize) || 0);
            }
          }
        );
        if (!result?.path) throw new Error("Download finished without a file");
        return result.path;
      } finally {
        activeTags.delete(tag);
      }
    },

    cancelAll() {
      const tags = Array.from(activeTags);
      activeTags.clear();
      tags.forEach((tag) => {
        native.call("net.cancel", { tag }).catch(() => {});
      });
      return tags.length;
    }
  };

  // ----------------------------------------------------------------- avplay

  function normalizeRotation(value) {
    const deg = ((Math.round(Number(value) / 90) * 90) % 360 + 360) % 360;
    return Number.isFinite(deg) ? deg : 0;
  }

  // The player whose clip is on screen. Only this player can stop the native layer,
  // and only when it is not holding its last frame (still mode).
  let owner = null;
  // A clip is being started by the native layer. Its errors come back through the
  // play() promise, so the playback event for the same error is ignored.
  let startsInFlight = 0;
  let playbackAttached = false;

  function attachPlaybackEvents() {
    if (playbackAttached || !host?.onPlayback) return;
    playbackAttached = true;
    host.onPlayback((event) => {
      const player = owner;
      if (!player || !event) return;
      if (event.url && player.playedUrl && event.url !== player.playedUrl) return;
      if (event.type === "ended") {
        callListener(player, "onstreamcompleted");
      } else if (event.type === "error" && startsInFlight === 0) {
        owner = null;
        player.state = "IDLE";
        callListener(player, "onerror", event.message || "Video playback failed");
      }
    });
  }

  function callListener(player, name, arg) {
    try {
      const listener = player.listener;
      if (listener && typeof listener[name] === "function") listener[name](arg);
    } catch (err) {
      console.warn("[TomorrowOS][avplay] listener threw", name, err);
    }
  }

  function isSupersededError(err) {
    const text = String(err?.message || err || "");
    return /Replaced by another clip|Playback was stopped/i.test(text);
  }

  // Same calls as a Tizen AVPlay player, so main.js keeps its slot logic.
  class AvPlayer {
    constructor() {
      this.listener = null;
      this.url = null;
      this.playedUrl = null;
      this.rotationDeg = 0;
      this.seekMs = 0;
      this.still = false;
      this.state = "NONE";
      this.startToken = 0;
      this.starting = false;
    }

    open(uri) {
      this.url = String(uri || "");
      this.seekMs = 0;
      this.still = false;
      this.state = "IDLE";
    }

    setListener(listener) {
      this.listener = listener || null;
    }

    // The native layer fills the screen. These two exist only for main.js.
    setDisplayRect() {}
    setDisplayMethod() {}

    setDisplayRotation(value) {
      this.rotationDeg = normalizeRotation(value);
    }

    setVideoStillMode(value) {
      this.still = String(value) === "true";
    }

    seekTo(ms) {
      this.seekMs = Math.max(0, Number(ms) || 0);
    }

    getState() {
      return this.state;
    }

    // The native player prepares while it starts, so there is nothing to wait for.
    prepare() {
      if (!this.url) throw new Error("No video address");
      this.state = "READY";
    }

    prepareAsync(onReady, onError) {
      if (!this.url) {
        if (typeof onError === "function") Promise.resolve().then(() => onError("No video address"));
        return;
      }
      this.state = "READY";
      if (typeof onReady === "function") Promise.resolve().then(onReady);
    }

    play() {
      if (!this.url) throw new Error("No video address");
      attachPlaybackEvents();
      const url = this.url;
      const seekMs = this.seekMs;
      this.seekMs = 0;
      this.startToken += 1;
      const token = this.startToken;
      this.starting = true;
      this.state = "PLAYING";
      startsInFlight += 1;

      host.play({ url, seekMs, rotationDeg: this.rotationDeg })
        .then(() => {
          startsInFlight -= 1;
          if (token !== this.startToken) return;
          this.starting = false;
          this.playedUrl = url;
          owner = this;
          callListener(this, "oncurrentplaytime");
        })
        .catch((err) => {
          startsInFlight -= 1;
          if (token !== this.startToken) return;
          this.starting = false;
          if (isSupersededError(err)) return;
          this.state = "IDLE";
          callListener(this, "onerror", err?.message || String(err || "Video playback failed"));
        });
    }

    // In still mode the clip stays on screen: the next clip replaces it when its
    // first frame is ready. Otherwise the native player is stopped.
    stop() {
      const wasStarting = this.starting;
      this.starting = false;
      this.startToken += 1;
      this.state = "IDLE";
      if (owner === this && !this.still) {
        owner = null;
        host.stop().catch(() => {});
      } else if (wasStarting && !this.still) {
        host.stop().catch(() => {});
      }
    }

    close() {
      this.stop();
      this.state = "NONE";
    }
  }

  const avplay = {
    available() {
      try {
        return !!host && host.id === "novastar" && host.getCapabilities().playback === true;
      } catch (_) {
        return false;
      }
    },

    getPlayer() {
      return new AvPlayer();
    },

    // Stops the native player, even if this page has forgotten that it started a
    // clip (the app's player survives a page reload).
    stopAll() {
      owner = null;
      startsInFlight = 0;
      if (host?.stop) host.stop().catch(() => {});
    }
  };

  root.AndroidPlatform = { device, fs, net, avplay, fileUri, pathFromUri };
})(window);
