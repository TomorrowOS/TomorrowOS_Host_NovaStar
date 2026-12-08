package com.tomorrowos.host.novastar

object HostConstants {
    // The host page and the application page are served from two names that do not
    // exist on the network. The app answers for both, so the browser treats them as
    // two different origins and the application cannot reach the host page.
    const val HOST_DOMAIN = "appassets.androidplatform.net"
    const val GUEST_DOMAIN = "guest.appassets.androidplatform.net"
    const val HOST_ORIGIN = "https://$HOST_DOMAIN"
    const val GUEST_ORIGIN = "https://$GUEST_DOMAIN"
    const val HOST_URL = "$HOST_ORIGIN/index.html"

    const val HOST_ID = "novastar"
    const val BRIDGE_NAME = "TomorrowOSNative"

    // Files are addressed with the same virtual paths as on Tizen.
    const val VIRTUAL_ROOT = "downloads/tomorrowos"
    const val FILES_URL_PREFIX = "/files/"
    const val ASSET_ROOT = "www"

    // Folders inside the virtual root, and which origin may read them.
    const val DIR_RUNTIME = "host-runtime"
    const val DIR_APPS = "apps"
    const val DIR_GUEST = "guest"

    // The built-in player keeps the media it downloads in "current". Pictures and
    // video are read by the host page itself. Widgets are other people's pages, so
    // "current/widgets" is read from the guest origin only.
    const val DIR_CURRENT = "current"
    const val DIR_WIDGETS = "widgets"

    /** Pages that get the bridge token written into them. */
    val TOKEN_PAGES = setOf("index.html", "builtin/index.html")

    const val READ_LIMIT_BYTES = 8L * 1024L * 1024L
    const val DEFAULT_RUNTIME_URL = "https://tmr.sh/runtime"

    // Intent extras, for example: adb shell am start -n <package>/.MainActivity --es runtimeUrl https://...
    const val EXTRA_RUNTIME_URL = "runtimeUrl"
    const val EXTRA_OPEN_SETUP = "runtimeSetup"

    const val USER_AGENT_SUFFIX = "TomorrowOS-NovaStar/1.0"
}
