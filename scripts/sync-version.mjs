import { readFileSync, writeFileSync } from 'node:fs'
import { strict as assert } from 'node:assert'

const read = path => readFileSync(path, 'utf8')
const { version } = JSON.parse(read('package.json'))
const check = process.argv.includes('--check')
assert.match(version, /^(?:0|[1-9]\d?)(?:\.(?:0|[1-9]\d?)){2}$/)
const [major, minor, patch] = version.split('.').map(Number)
const build = major * 10000 + minor * 100 + patch
assert(build > 0)
if (check) {
  const lock = JSON.parse(read('package-lock.json'))
  assert.equal(lock.version, version)
  assert.equal(lock.packages[''].version, version)
  if (process.env.GITHUB_REF_TYPE === 'tag') {
    assert.equal(process.env.GITHUB_REF_NAME, `v${version}`, 'Release tag must match package.json')
  }
}

function sync(path, replacements) {
  const current = read(path)
  let updated = current
  for (const [pattern, value] of replacements) {
    assert.match(updated, pattern, `Missing version field in ${path}`)
    updated = updated.replace(pattern, value)
  }
  if (current === updated) return
  assert(!check, `Version mismatch in ${path}. Run npm run version.`)
  writeFileSync(path, updated)
}

sync('apple/project.yml', [
  [/MARKETING_VERSION: "[\d.]+"/g, `MARKETING_VERSION: "${version}"`],
  [/CURRENT_PROJECT_VERSION: "\d+"/g, `CURRENT_PROJECT_VERSION: "${build}"`],
])
sync('apple/BiliMusic.xcodeproj/project.pbxproj', [
  [/MARKETING_VERSION = [\d.]+;/g, `MARKETING_VERSION = ${version};`],
  [/CURRENT_PROJECT_VERSION = \d+;/g, `CURRENT_PROJECT_VERSION = ${build};`],
])
sync('platform/HarmonyOS/AppScope/app.json5', [
  [/"versionName": "[\d.]+"/g, `"versionName": "${version}"`],
  [/"versionCode": \d+/g, `"versionCode": ${build * 100}`],
])
console.log(`BiliMusic v${version} (${build})`)
