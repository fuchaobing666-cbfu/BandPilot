/**
 * 把 manifest.json 的 versionName 同步进 src/const/version.js。
 *
 * 为什么要这一步：Vela 运行时读不到 manifest，版本号只能是一个写死的常量。
 * 之前这个常量散在 index 页里，about 页要显示版本就得再抄一份，抄错就会出现
 * "页面显示 1.0.13、实际上报 1.0.14"。现在收敛到一个文件，构建前跑一次。
 *
 * 只在值不一致时写文件，避免每次构建都产生 git diff。
 */
const fs = require('fs')
const path = require('path')

const root = path.resolve(__dirname, '..')
const manifest = JSON.parse(fs.readFileSync(path.join(root, 'src/manifest.json'), 'utf8'))
const target = path.join(root, 'src/const/version.js')

const src = fs.readFileSync(target, 'utf8')
const next = src.replace(/export default '[^']*'/, `export default '${manifest.versionName}'`)

if (next !== src) {
  fs.writeFileSync(target, next, 'utf8')
  console.log(`[sync-version] APP_VER -> ${manifest.versionName}`)
} else {
  console.log(`[sync-version] APP_VER 已是 ${manifest.versionName}`)
}

// 常量必须单点：index.ux 里残留一份硬编码就会覆盖 import，悄悄回退到旧版本
const idx = path.join(root, 'src/pages/index/index.ux')
if (/const APP_VER = '/.test(fs.readFileSync(idx, 'utf8'))) {
  throw new Error('[sync-version] index.ux 里还有 const APP_VER 硬编码，改成从 const/version 引入')
}