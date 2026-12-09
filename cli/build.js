// Builds the NovaStar host APK.
//
//   node cli/build.js                      stage + release build + sign with the platform key
//   node cli/build.js --stage-only         only copy the web files into the Android project
//   node cli/build.js --debug              debug build (debug key, cannot use system permissions)
//
// Options:
//   --key  <platform.pk8>        default: signing/platform.pk8 or %NOVASTAR_KEY_DIR%/platform.pk8
//   --cert <platform.x509.pem>   default: signing/platform.x509.pem or %NOVASTAR_KEY_DIR%/platform.x509.pem
//   --sdk  <Android SDK folder>  default: %ANDROID_HOME% or %ANDROID_SDK_ROOT%
//
// The platform key is the one NovaStar supplies for the device. It is never copied
// into this repository (see .gitignore).
import fs from "fs";
import path from "path";
import { execFileSync } from "child_process";
import { fileURLToPath } from "url";

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), "..");
const RUNTIME_ROOT = path.resolve(ROOT, "..", "TomorrowOS Runtime");
const ANDROID_DIR = path.join(ROOT, "android");
const WWW_DIR = path.join(ANDROID_DIR, "app", "src", "main", "assets", "www");
const OUT_DIR = path.join(ROOT, "build", "android");
const IS_WINDOWS = process.platform === "win32";

const args = process.argv.slice(2);

function flag(name) {
  return args.includes(`--${name}`);
}

function option(name, fallback = null) {
  const index = args.indexOf(`--${name}`);
  if (index === -1) return fallback;
  return args[index + 1] || fallback;
}

function fail(message) {
  console.error(`\nBuild failed: ${message}`);
  process.exit(1);
}

function copyDir(src, dest) {
  if (!fs.existsSync(src)) fail(`Source folder does not exist: ${src}`);
  fs.mkdirSync(dest, { recursive: true });
  for (const name of fs.readdirSync(src)) {
    const from = path.join(src, name);
    const to = path.join(dest, name);
    if (fs.lstatSync(from).isDirectory()) copyDir(from, to);
    else fs.copyFileSync(from, to);
  }
}

function copyFile(src, dest) {
  if (!fs.existsSync(src)) fail(`Source file does not exist: ${src}`);
  fs.mkdirSync(path.dirname(dest), { recursive: true });
  fs.copyFileSync(src, dest);
}

function stageWeb() {
  fs.rmSync(WWW_DIR, { recursive: true, force: true });
  fs.mkdirSync(WWW_DIR, { recursive: true });
  copyDir(path.join(ROOT, "host"), path.join(WWW_DIR, "host"));
  copyDir(path.join(ROOT, "builtin"), path.join(WWW_DIR, "builtin"));
  copyDir(path.join(RUNTIME_ROOT, "runtime"), path.join(WWW_DIR, "runtime"));
  for (const file of ["runtime-config.js", "manifest.json"]) {
    copyFile(path.join(RUNTIME_ROOT, file), path.join(WWW_DIR, file));
  }
  copyFile(path.join(ROOT, "index.html"), path.join(WWW_DIR, "index.html"));
  // The app serves its own host-config.js at run time. This copy is the fallback.
  fs.writeFileSync(
    path.join(WWW_DIR, "host-config.js"),
    "window.TOMORROWOS_HOST_CONFIG = { id: \"novastar\", runtimeBase: \"./\", defaultRuntimeUrl: \"https://tmr.sh/runtime\", autoStart: false };\n"
  );
  console.log(`Web files staged in ${WWW_DIR}`);
}

function findSdkTool(sdk, name) {
  const buildTools = path.join(sdk, "build-tools");
  if (!fs.existsSync(buildTools)) return null;
  const versions = fs.readdirSync(buildTools).sort((a, b) => b.localeCompare(a, undefined, { numeric: true }));
  for (const version of versions) {
    const candidates = IS_WINDOWS
      ? [path.join(buildTools, version, `${name}.bat`), path.join(buildTools, version, `${name}.exe`)]
      : [path.join(buildTools, version, name)];
    for (const candidate of candidates) {
      if (fs.existsSync(candidate)) return candidate;
    }
  }
  return null;
}

function quoteForShell(value) {
  return /[\s"]/.test(value) ? `"${value.replace(/"/g, '\\"')}"` : value;
}

function run(command, commandArgs, cwd) {
  // .bat files must go through the shell on Windows. The shell does not quote
  // arguments, and the project path contains spaces, so quote them here.
  if (IS_WINDOWS && /\.(bat|cmd)$/i.test(command)) {
    execFileSync(quoteForShell(command), commandArgs.map(quoteForShell), { cwd, stdio: "inherit", shell: true });
    return;
  }
  execFileSync(command, commandArgs, { cwd, stdio: "inherit" });
}

function gradleCommand() {
  const wrapper = path.join(ANDROID_DIR, IS_WINDOWS ? "gradlew.bat" : "gradlew");
  if (fs.existsSync(wrapper)) return wrapper;
  return IS_WINDOWS ? "gradle.bat" : "gradle";
}

function keyFile(optionName, fileName) {
  const explicit = option(optionName);
  const candidates = [
    explicit,
    path.join(ROOT, "signing", fileName),
    process.env.NOVASTAR_KEY_DIR ? path.join(process.env.NOVASTAR_KEY_DIR, fileName) : null
  ].filter(Boolean);
  const found = candidates.find((candidate) => fs.existsSync(candidate));
  if (!found) fail(`Cannot find ${fileName}. Pass --${optionName} or put it in signing/.`);
  return found;
}

stageWeb();
if (flag("stage-only")) process.exit(0);

const debug = flag("debug");
try {
  run(gradleCommand(), [debug ? "assembleDebug" : "assembleRelease"], ANDROID_DIR);
} catch {
  fail("Gradle did not finish. Check the messages above.");
}

fs.mkdirSync(OUT_DIR, { recursive: true });
const outputs = path.join(ANDROID_DIR, "app", "build", "outputs", "apk", debug ? "debug" : "release");

if (debug) {
  const apk = path.join(outputs, "app-debug.apk");
  if (!fs.existsSync(apk)) fail(`Gradle did not produce ${apk}`);
  const target = path.join(OUT_DIR, "tomorrowos-host-novastar-debug.apk");
  fs.copyFileSync(apk, target);
  console.log(`\nDebug APK: ${target}`);
  process.exit(0);
}

const sdk = option("sdk") || process.env.ANDROID_HOME || process.env.ANDROID_SDK_ROOT;
if (!sdk) fail("Android SDK folder not found. Set ANDROID_HOME or pass --sdk.");
const zipalign = findSdkTool(sdk, "zipalign");
const apksigner = findSdkTool(sdk, "apksigner");
if (!zipalign || !apksigner) fail(`zipalign or apksigner not found in ${path.join(sdk, "build-tools")}`);

const unsigned = path.join(outputs, "app-release-unsigned.apk");
if (!fs.existsSync(unsigned)) fail(`Gradle did not produce ${unsigned}`);

const aligned = path.join(OUT_DIR, "aligned.apk");
const signed = path.join(OUT_DIR, "tomorrowos-host-novastar.apk");
fs.rmSync(aligned, { force: true });
fs.rmSync(signed, { force: true });

// Alignment must happen before signing. apksigner writes v1 and v2 signatures,
// which Android 11 needs for an app that targets API 30.
run(zipalign, ["-p", "4", unsigned, aligned], ROOT);
run(apksigner, [
  "sign",
  "--key", keyFile("key", "platform.pk8"),
  "--cert", keyFile("cert", "platform.x509.pem"),
  "--v1-signing-enabled", "true",
  "--v2-signing-enabled", "true",
  "--out", signed,
  aligned
], ROOT);
fs.rmSync(aligned, { force: true });
run(apksigner, ["verify", "--verbose", signed], ROOT);
console.log(`\nSigned APK: ${signed}`);
