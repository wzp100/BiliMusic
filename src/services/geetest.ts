/**
 * 极验（geetest v3）人机验证
 *
 * B站密码登录和发送短信验证码前都要求完成极验。这里按需加载官方 SDK，
 * 以弹窗（product: 'bind'）形式让用户完成验证，返回提交登录所需的三元组。
 */

interface GeetestValidate {
  geetest_challenge: string
  geetest_validate: string
  geetest_seccode: string
}

interface GeetestCaptcha {
  onReady: (cb: () => void) => GeetestCaptcha
  onSuccess: (cb: () => void) => GeetestCaptcha
  onError: (cb: (error?: { msg?: string; error_code?: string }) => void) => GeetestCaptcha
  onClose?: (cb: () => void) => GeetestCaptcha
  verify: () => void
  getValidate: () => GeetestValidate | false
  destroy?: () => void
}

declare global {
  interface Window {
    initGeetest?: (config: Record<string, unknown>, callback: (captcha: GeetestCaptcha) => void) => void
  }
}

const GEETEST_SDK = 'https://static.geetest.com/static/tools/gt.js'

export class CaptchaCancelledError extends Error {
  constructor() {
    super('已取消人机验证')
    this.name = 'CaptchaCancelledError'
  }
}

let sdkLoader: Promise<void> | null = null

function loadSdk(): Promise<void> {
  if (window.initGeetest) return Promise.resolve()
  if (!sdkLoader) {
    sdkLoader = new Promise<void>((resolve, reject) => {
      const script = document.createElement('script')
      script.src = GEETEST_SDK
      script.async = true
      script.onload = () => (window.initGeetest ? resolve() : reject(new Error('人机验证组件加载失败')))
      script.onerror = () => {
        sdkLoader = null
        script.remove()
        reject(new Error('人机验证组件加载失败，请检查网络'))
      }
      document.head.appendChild(script)
    })
  }
  return sdkLoader
}

export async function solveGeetest(gt: string, challenge: string): Promise<{ challenge: string; validate: string; seccode: string }> {
  await loadSdk()
  return new Promise((resolve, reject) => {
    window.initGeetest!(
      { gt, challenge, offline: false, new_captcha: true, product: 'bind', https: true, lang: 'zh-cn' },
      (captcha) => {
        let settled = false
        const finish = (fn: () => void) => {
          if (settled) return
          settled = true
          fn()
          // 延后销毁，避免打断极验自身的收尾动画
          setTimeout(() => captcha.destroy?.(), 600)
        }
        captcha.onReady(() => captcha.verify())
        captcha.onSuccess(() => {
          const result = captcha.getValidate()
          finish(() => result
            ? resolve({ challenge: result.geetest_challenge, validate: result.geetest_validate, seccode: result.geetest_seccode })
            : reject(new Error('人机验证未通过，请重试')))
        })
        captcha.onError((error) => finish(() => reject(new Error(error?.msg || '人机验证出错，请重试'))))
        captcha.onClose?.(() => finish(() => reject(new CaptchaCancelledError())))
      },
    )
  })
}
