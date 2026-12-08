// Development loads the shared runtime beside this folder (open index.html in a
// browser). On the screen the Android app serves its own host-config.js, which
// adds autoStart and any address sent to the device from outside.
// cli/build.js rewrites runtimeBase to ./ inside the APK.
window.TOMORROWOS_HOST_CONFIG = {
  id: "novastar",
  runtimeBase: "../TomorrowOS Runtime/",
  defaultRuntimeUrl: "https://tmr.sh/runtime",
  autoStart: false
};
