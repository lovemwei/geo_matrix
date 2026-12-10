#!/usr/bin/env node
/**
 * 第三方依赖许可扫描（CI 与本地共用，不引入额外 npm 依赖）。
 *
 * 用法：
 *   node scripts/license-scan.mjs frontend [--lock frontend/package-lock.json] [--include-dev]
 *   node scripts/license-scan.mjs backend [THIRD-PARTY.txt] [--include-weak-as-error]
 *
 * 后端清单由 Maven 官方许可插件生成（读的是 effective pom，能继承父 pom 的许可声明）：
 *   mvn -B -f backend/pom.xml org.codehaus.mojo:license-maven-plugin:2.4.0:add-third-party
 *   # 产物默认在 backend/target/generated-sources/license/THIRD-PARTY.txt
 *
 * 判定口径（详见 doc/分支策略与持续集成.md）：
 *   - 强 / 网络传染性许可（GPL、AGPL、SSPL、CPAL、OSL、EUPL、RPL、APSL、Commons Clause）判失败；
 *   - 带例外条款的 GPL（Classpath Exception / Universal FOSS Exception）与弱传染（LGPL、MPL、EPL、
 *     CDDL）放行但列出，复用前须在登记表写明用法与义务；
 *   - 未识别许可只列出不失败，避免元数据缺失卡住流水线，但需人工补齐登记。
 */
import { readFileSync, existsSync } from 'node:fs'

const DENY_RULES = [
  { re: /(^|[^a-z])agpl|affero/i, label: 'AGPL' },
  { re: /sspl|server side public license|commons clause/i, label: 'SSPL/Commons Clause' },
  {
    re: /cpal|common public attribution|open software license|(^|[^a-z])osl([^a-z]|$)|european union public licen[cs]e|(^|[^a-z])eupl([^a-z]|$)|reciprocal public license|(^|[^a-z])rpl([^a-z]|$)|apple public source|(^|[^a-z])apsl([^a-z]|$)/i,
    label: '网络传染性许可',
  },
  { re: /(^|[^a-z])gpl|general public licen[cs]e/i, label: 'GPL' },
]

const EXCEPTION_RULES = [
  { re: /classpath exception|universal foss exception|foss exception|w\/ ?cpe|(^|[^a-z])cpe([^a-z]|$)/i, label: 'GPL 例外条款' },
]

const WEAK_RULES = [
  { re: /(^|[^a-z])lgpl|lesser general public licen[cs]e/i, label: 'LGPL' },
  { re: /mozilla public licen[cs]e|(^|[^a-z])mpl([^a-z]|$)/i, label: 'MPL' },
  { re: /eclipse public licen[cs]e|(^|[^a-z])epl([^a-z]|$)/i, label: 'EPL' },
  { re: /(^|[^a-z])cddl([^a-z]|$)/i, label: 'CDDL' },
]

const OK_RULES = [
  /(^|[^a-z])mit([^a-z]|$)/i, /apache/i, /(^|[^a-z])bsd([^a-z]|$)/i, /(^|[^a-z])isc([^a-z]|$)/i,
  /0bsd/i, /unlicense|public domain/i, /cc0/i, /zlib/i, /boost/i, /eclipse distribution/i,
  /(^|[^a-z])edl([^a-z]|$)/i,
  /bouncy castle/i, /python software foundation|(^|[^a-z])psf([^a-z]|$)/i, /wtfpl/i,
  /artistic licen[cs]e/i,
]

export function classify(raw) {
  const text = String(raw ?? '').trim()
  if (!text) return 'unknown'
  if (EXCEPTION_RULES.some((rule) => rule.re.test(text))) return 'weak'
  if (DENY_RULES.some((rule) => rule.re.test(text))) return 'deny'
  if (WEAK_RULES.some((rule) => rule.re.test(text))) return 'weak'
  if (OK_RULES.some((rule) => rule.test(text))) return 'ok'
  return 'unknown'
}

/** Maven 插件产物里，正文行形如：(许可1) (许可2) 展示名 (group:artifact:version - url)。 */
function isLicenseLike(name) {
  return /licen[cs]e|(^|[^a-z])(gpl|lgpl|agpl|epl|mpl|cddl|mit|bsd|isc|apache|cc0|unlicense|zlib|edl|boost|bouncy|cpe)([^a-z]|$)/i
    .test(name) || /\d/.test(name)
}

function parseThirdParty(text) {
  const entries = []
  for (const line of text.split(/\r?\n/)) {
    if (!/^\s+\(/.test(line)) continue
    const groups = [...line.matchAll(/\(([^()]*)\)/g)]
    const coordinateIndex = groups.findIndex((group) =>
      /^[\w.\-]+:[\w.\-]+:[\w.\-]+(\s+-\s+\S+)?$/.test(group[1]))
    if (coordinateIndex < 0) continue
    const coordinate = groups[coordinateIndex][1].split(' - ')[0].trim()
    const licenses = groups.slice(0, coordinateIndex)
      .map((group) => group[1].trim())
      .filter((name) => isLicenseLike(name))
    if (!licenses.length) entries.push({ coordinate, license: '(未声明)' })
    else for (const license of licenses) entries.push({ coordinate, license })
  }
  return entries
}

function scanFrontend(lockPath, includeDev) {
  if (!existsSync(lockPath)) throw new Error('找不到锁文件：' + lockPath)
  const lock = JSON.parse(readFileSync(lockPath, 'utf8'))
  const entries = []
  for (const [path, meta] of Object.entries(lock.packages ?? {})) {
    if (!path) continue
    if (meta.link === true) continue
    if (!includeDev && meta.dev === true) continue
    entries.push({ coordinate: path.replace(/^node_modules\//, ''), license: meta.license })
  }
  return entries
}

function report(mode, entries, weakAsError) {
  const buckets = { ok: [], weak: [], unknown: [], deny: [] }
  for (const entry of entries) buckets[classify(entry.license)].push(entry)
  const distinct = (list) => [...new Set(list.map((item) => item.license || '(缺失)'))]
  const coordinates = (list) => [...new Set(list.map((item) => item.coordinate))]

  console.log('[' + mode + '] 依赖 ' + entries.length + ' 项：放行 ' + buckets.ok.length
    + '、例外/弱传染 ' + buckets.weak.length + '、未识别 ' + buckets.unknown.length
    + '、违规 ' + buckets.deny.length)
  if (buckets.weak.length) {
    console.log('  例外/弱传染（放行，复用需登记义务）：' + distinct(buckets.weak).join(' | '))
    console.log('    ' + coordinates(buckets.weak).join(', '))
  }
  if (buckets.unknown.length) {
    console.log('  未识别（需人工确认并补登记）：' + distinct(buckets.unknown).join(' | '))
    console.log('    ' + coordinates(buckets.unknown).join(', '))
  }
  if (buckets.deny.length) {
    console.error('  违规许可：')
    for (const item of buckets.deny) console.error('    ' + item.coordinate + ' -> ' + item.license)
  }
  if (weakAsError && buckets.weak.length) {
    console.error('  按参数要求，例外/弱传染同样视为失败')
    return false
  }
  return buckets.deny.length === 0
}

function flag(args, name) {
  const index = args.indexOf(name)
  if (index < 0) return undefined
  args.splice(index, 1)
  return true
}

export function main(argv) {
  const args = argv.slice(2)
  const mode = args.shift() ?? 'frontend'
  const weakAsError = Boolean(flag(args, '--include-weak-as-error'))
  const includeDev = Boolean(flag(args, '--include-dev'))
  if (mode === 'frontend') {
    const lockIndex = args.indexOf('--lock')
    const lockPath = lockIndex >= 0 ? args.splice(lockIndex, 2)[1] : 'frontend/package-lock.json'
    return report('frontend', scanFrontend(lockPath, includeDev), weakAsError) ? 0 : 1
  }
  if (mode === 'backend') {
    const file = args[0] ?? 'backend/target/generated-sources/license/THIRD-PARTY.txt'
    if (!existsSync(file)) {
      console.error('找不到第三方清单：' + file + '（先运行 mvn license:add-third-party）')
      return 2
    }
    const entries = parseThirdParty(readFileSync(file, 'utf8'))
    if (!entries.length) {
      console.error('清单为空：' + file)
      return 2
    }
    return report('backend', entries, weakAsError) ? 0 : 1
  }
  console.error('用法：node scripts/license-scan.mjs frontend [--lock 文件] [--include-dev]')
  console.error('      node scripts/license-scan.mjs backend [THIRD-PARTY.txt] [--include-weak-as-error]')
  return 2
}

const invokedPath = process.argv[1]?.replace(/\\/g, '/') ?? ''
if (invokedPath.endsWith('scripts/license-scan.mjs') || invokedPath.endsWith('license-scan.mjs')) {
  process.exit(main(process.argv))
}
