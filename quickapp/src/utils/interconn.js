import interconnect from '@system.interconnect'
import APP_VER from '../const/version'

// 与手机端 Bridge App 通信的封装。
// 协议：JSON 字符串，形如 {"tag":"cmd","action":"volume_up"}
//
// 多页面注意：interconnect.instance() 是全局单例，onmessage 只能有一个。
// 因此这里用 共享分发表 + 每实例注册/注销 的方式，避免第二个页面把第一个页面的监听顶掉。

const shared = {
  hooked: false,
  listeners: {}, // tag -> [fn, ...]
  statusListeners: []
}

export default class Interconn {
  constructor() {
    this.conn = interconnect.instance()
    this.mySubs = [] // [tag, fn] 本实例注册过的

    if (!shared.hooked) {
      shared.hooked = true
      this.conn.onmessage = ({ data }) => {
        let msg
        try {
          msg = JSON.parse(data)
        } catch (e) {
          return
        }
        const cbs = shared.listeners[msg.tag]
        if (cbs) cbs.slice().forEach((fn) => fn(msg))
      }
      const fire = (status) => shared.statusListeners.slice().forEach((fn) => fn(status))
      this.conn.onopen = () => fire('open')
      this.conn.onclose = () => fire('close')
      this.conn.onerror = () => fire('error')
    }
  }

  send(tag, payload = {}, timeoutMs = 3000) {
    // 每条消息都捎上手环版本：手机端据此在界面上显示"手环版本"，
    // 不必等 diag 那种诊断日志，也不用额外加一条握手命令。
    const data = Object.assign({}, payload, { tag, ver: APP_VER })
    return new Promise((resolve, reject) => {
      let settled = false
      const done = (fn, v) => {
        if (settled) return
        settled = true
        clearTimeout(timer)
        fn(v)
      }
      // 底层没有回调时（蓝牙节点掉了、通道没建好）success/fail 可能一个都不来，
      // 不设兜底就会一直 pending，页面永远停在"连接中"。超时按发送失败处理。
      const timer = setTimeout(() => done(reject, new Error('send timeout')), timeoutMs)
      this.conn.send({
        data,
        success: (r) => done(resolve, r),
        fail: (e) => done(reject, e)
      })
    })
  }

  addListener(tag, fn) {
    const list = shared.listeners[tag] || (shared.listeners[tag] = [])
    list.push(fn)
    this.mySubs.push([tag, fn])
  }

  addStatusListener(fn) {
    shared.statusListeners.push(fn)
    this.mySubs.push([null, fn])
  }

  /**
   * 页面从后台返回前台时调用：把全局单例 conn 的消息回调重新挂到本页的分发表。
   *
   * 根因（诊断日志证实）：interconnect.instance() 是全局单例，onmessage 只能有一个。
   * 进入「应用」页时，apps 页的 Interconn 实例会覆盖 conn.onmessage；返回首页后
   * 这个回调仍指向 apps 页，导致 index 页收不到任何 ack —— 手机明明回了 pong/status，
   * 手环首页却无动于衷，4 秒看门狗据此误判"手机无响应"。退出重进应用会重新走
   * 构造流程、再次挂载 onmessage，所以只有那样才恢复。
   *
   * 修复：每个页面 onShow 时强制重挂回调到自己的 shared 分发表（幂等，不清空监听）。
   */
  rebindDispatcher() {
    const conn = interconnect.instance()
    shared.hooked = true
    conn.onmessage = ({ data }) => {
      let msg
      try {
        msg = JSON.parse(data)
      } catch (e) {
        return
      }
      const cbs = shared.listeners[msg.tag]
      if (cbs) cbs.slice().forEach((fn) => fn(msg))
    }
    const fire = (status) => shared.statusListeners.slice().forEach((fn) => fn(status))
    conn.onopen = () => fire('open')
    conn.onclose = () => fire('close')
    conn.onerror = () => fire('error')
  }

  /** 页面 onDestroy 时调用，清理本实例的监听 */
  removeAll() {
    this.mySubs.forEach(([tag, fn]) => {
      if (tag === null) {
        const i = shared.statusListeners.indexOf(fn)
        if (i >= 0) shared.statusListeners.splice(i, 1)
      } else {
        const list = shared.listeners[tag]
        if (list) {
          const i = list.indexOf(fn)
          if (i >= 0) list.splice(i, 1)
        }
      }
    })
    this.mySubs = []
  }

  // 手机端 companion app 是否可用。
  // getApkStatus() 返回的是字符串（'CONNECTED' / 其它），不是布尔值；
  // 直接 return 原值会让"未连接"也变成真值，页面就永远显示"连接中"。
  get available() {
    try {
      const s = this.conn.getApkStatus()
      if (s === true) return true
      if (typeof s === 'string') return s.toUpperCase() === 'CONNECTED'
      return false
    } catch (e) {
      return false
    }
  }
}
