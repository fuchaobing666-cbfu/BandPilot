// 手环快应用版本号，唯一来源。
//
// 值由 tools/sync-version.js 在构建前从 src/manifest.json 的 versionName 写入，
// 手不要改这里 —— 改 manifest，构建会自动同步。
//
// 为什么单独一个文件：index 页要把版本号打在诊断里，about 页要把它显示出来，
// 两页共用一个常量，避免出现"页面显示 1.0.13、实际上报 1.0.14"这种事。
export default '1.0.15'