import { spawnSync } from 'node:child_process'
import fs from 'node:fs'
import path from 'node:path'

const root = process.cwd()
const androidRoot = path.join(root, 'android')
const gradleFile = process.platform === 'win32' ? 'gradlew.bat' : 'gradlew'
const gradlePath = path.join(androidRoot, gradleFile)
const variant =
  process.env.ANDROID_BUILD_TYPE === 'release' ? 'release' : 'debug'
const task = variant === 'release' ? 'assembleRelease' : 'assembleDebug'
const pkg = JSON.parse(fs.readFileSync(path.join(root, 'package.json'), 'utf8'))

if (!fs.existsSync(gradlePath)) {
  console.error(
    'Android Gradle wrapper not found. Run npm run android:sync first.',
  )
  process.exit(1)
}

const gradleCommand =
  process.platform === 'win32'
    ? process.env.ComSpec || 'cmd.exe'
    : 'bash'
const gradleArgs =
  process.platform === 'win32'
    ? ['/d', '/c', gradleFile, task, '--no-daemon']
    : [gradleFile, task, '--no-daemon']

const result = spawnSync(gradleCommand, gradleArgs, {
  cwd: androidRoot,
  stdio: 'inherit',
  env: {
    ...process.env,
    ANDROID_VERSION_NAME: process.env.ANDROID_VERSION_NAME || pkg.version,
  },
})

if (result.error) {
  console.error(result.error.message)
}

if (result.status !== 0) {
  process.exit(result.status ?? 1)
}

const apkName = variant === 'release' ? 'app-release.apk' : 'app-debug.apk'
const source = path.join(
  androidRoot,
  'app',
  'build',
  'outputs',
  'apk',
  variant,
  apkName,
)
const releaseDir = path.join(root, 'release')
const destination = path.join(
  releaseDir,
  `BiliMusic-Android-${pkg.version}-${variant}.apk`,
)

if (!fs.existsSync(source)) {
  console.error(`Android APK not found: ${source}`)
  process.exit(1)
}

fs.mkdirSync(releaseDir, { recursive: true })
fs.copyFileSync(source, destination)
console.log(`Android APK: ${path.relative(root, destination)}`)
