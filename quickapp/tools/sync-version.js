/**
 * 把 manifest.json 的 versionName 同步进 index.ux 的 APP_VER 常量。
 *
 * 为什么要这一步：Vela 运行时读不到 manifest，手环上报诊断时只能带一个写死的常量。
 * 之前那个常量一直停在 1.0.0beta，手机端 rememberBandVer 记下的版本是错的，
 * 排查"两端版本是否一致"时会被误导。构建前跑一次，值永远跟 manifest 对齐。
 *
 * 只在值不一致时写文件，避免每次构建都产生 git diff。
 */
const fs = require('fs')
const path = require('path')

const root = path.resolve(__dirname, '..')
const manifest = JSON.parse(fs.readFileSync(path.join(root, 'src/manifest.json'), 'utf8'))
const target = path.join(root, 'src/pages/index/index.ux')

const src = fs.readFileSync(target, 'utf8')
const next = src.replace(/const APP_VER = '[^']*'/, `const APP_VER = '${manifest.versionName}'`)

if (next !== src) {
  fs.writeFileSync(target, next, 'utf8')
  console.log(`[sync-version] APP_VER -> ${manifest.versionName}`)
} else {
  console.log(`[sync-version] APP_VER 已是 ${manifest.versionName}`)
}