import { useState, useEffect, useCallback, useRef, type FormEvent } from 'react'
import { X, Loader2, Smartphone, CheckCircle2, AlertCircle, RefreshCw, Eye, EyeOff, ShieldCheck } from 'lucide-react'
import QRCode from 'qrcode'
import {
  generateQrCode,
  pollQrCode,
  verifyHuman,
  loginWithPassword,
  getSmsCountries,
  sendSmsCode,
  loginWithSms,
  type LoginOutcome,
} from '@/services/api'
import { CaptchaCancelledError } from '@/services/geetest'

type QrStatus = 'loading' | 'waiting' | 'scanned' | 'success' | 'expired' | 'error'
type LoginTab = 'qr' | 'password' | 'sms'

const TAB_STORAGE_KEY = 'bilimusic:login-tab'
const TABS: Array<{ id: LoginTab; label: string }> = [
  { id: 'qr', label: '扫码登录' },
  { id: 'password', label: '密码登录' },
  { id: 'sms', label: '短信登录' },
]

interface LoginDialogProps {
  onClose: () => void
  onSuccess: () => void
}

function loadLastTab(): LoginTab {
  try {
    const saved = localStorage.getItem(TAB_STORAGE_KEY)
    if (saved === 'qr' || saved === 'password' || saved === 'sms') return saved
  } catch {
    // 读取失败时回到默认的扫码登录
  }
  return 'qr'
}

export default function LoginDialog({ onClose, onSuccess }: LoginDialogProps) {
  const [tab, setTab] = useState<LoginTab>(loadLastTab)

  const switchTab = (next: LoginTab) => {
    setTab(next)
    try {
      localStorage.setItem(TAB_STORAGE_KEY, next)
    } catch {
      // 记不住上次选择也无妨
    }
  }

  // ESC 关闭
  useEffect(() => {
    const handler = (e: KeyboardEvent) => {
      if (e.key === 'Escape') onClose()
    }
    window.addEventListener('keydown', handler)
    return () => window.removeEventListener('keydown', handler)
  }, [onClose])

  return (
    <div
      style={{
        position: 'fixed',
        inset: 0,
        background: 'rgba(0,0,0,0.4)',
        backdropFilter: 'blur(8px)',
        WebkitBackdropFilter: 'blur(8px)',
        display: 'flex',
        alignItems: 'center',
        justifyContent: 'center',
        zIndex: 1000,
      }}
      onClick={(e) => { if (e.target === e.currentTarget) onClose() }}
    >
      <div
        className="glass-panel-heavy"
        style={{
          width: 380,
          maxWidth: 'calc(100vw - 32px)',
          padding: 'var(--space-2xl)',
          display: 'flex',
          flexDirection: 'column',
          alignItems: 'center',
          gap: 'var(--space-lg)',
          animation: 'fadeIn 250ms var(--easing-spring)',
        }}
      >
        <div style={{ width: '100%', display: 'flex', justifyContent: 'space-between', alignItems: 'center' }}>
          <h2 className="text-h2">登录 BiliBili</h2>
          <button
            onClick={onClose}
            aria-label="关闭"
            style={{ background: 'none', border: 'none', cursor: 'pointer', color: 'var(--color-muted)', padding: 4 }}
          >
            <X size={20} />
          </button>
        </div>

        <div className="login-tabs" role="tablist">
          {TABS.map((item) => (
            <button
              key={item.id}
              type="button"
              role="tab"
              aria-selected={tab === item.id}
              className={`login-tab ${tab === item.id ? 'is-active' : ''}`}
              onClick={() => switchTab(item.id)}
            >
              {item.label}
            </button>
          ))}
        </div>

        {tab === 'qr' && <QrLoginPanel onSuccess={onSuccess} />}
        {tab === 'password' && <PasswordLoginPanel onSuccess={onSuccess} onSwitchTab={switchTab} />}
        {tab === 'sms' && <SmsLoginPanel onSuccess={onSuccess} onSwitchTab={switchTab} />}
      </div>

      <style>{`
        @keyframes fadeIn {
          from { opacity: 0; transform: scale(0.95); }
          to { opacity: 1; transform: scale(1); }
        }
        @keyframes spin {
          from { transform: rotate(0deg); }
          to { transform: rotate(360deg); }
        }
      `}</style>
    </div>
  )
}

// ===== 扫码登录 =====

function QrLoginPanel({ onSuccess }: { onSuccess: () => void }) {
  const [status, setStatus] = useState<QrStatus>('loading')
  const [qrDataUrl, setQrDataUrl] = useState<string>('')
  const [countdown, setCountdown] = useState(180)
  const [errorMsg, setErrorMsg] = useState('')
  const pollTimerRef = useRef<ReturnType<typeof setInterval> | null>(null)
  const countdownRef = useRef<ReturnType<typeof setInterval> | null>(null)

  const stopPolling = useCallback(() => {
    if (pollTimerRef.current) {
      clearInterval(pollTimerRef.current)
      pollTimerRef.current = null
    }
    if (countdownRef.current) {
      clearInterval(countdownRef.current)
      countdownRef.current = null
    }
  }, [])

  // 轮询扫码状态
  const startPolling = useCallback((key: string) => {
    stopPolling()

    pollTimerRef.current = setInterval(async () => {
      try {
        const result = await pollQrCode(key)

        if (result.status === 0 || result.code === 0) {
          setStatus('success')
          stopPolling()
          setTimeout(() => onSuccess(), 800)
        } else if (result.status === 86090) {
          setStatus('scanned')
        } else if (result.code === 86038 || result.status === 86038) {
          setStatus('expired')
          stopPolling()
        }
      } catch {
        // 网络波动继续轮询，不中断流程
      }
    }, 2000)
  }, [onSuccess, stopPolling])

  // 生成二维码
  const generate = useCallback(async () => {
    setStatus('loading')
    setErrorMsg('')
    setCountdown(180)

    try {
      const data = await generateQrCode()
      const dataUrl = await QRCode.toDataURL(data.url, {
        width: 200,
        margin: 2,
        color: { dark: '#18191C', light: '#FFFFFF' },
      })
      setQrDataUrl(dataUrl)
      setStatus('waiting')
      startPolling(data.qrcodeKey)
    } catch (e: any) {
      setStatus('error')
      setErrorMsg(e.message || '生成二维码失败，请检查网络后重试')
    }
  }, [startPolling])

  // 倒计时
  useEffect(() => {
    if (status !== 'waiting' && status !== 'scanned') return

    countdownRef.current = setInterval(() => {
      setCountdown(prev => {
        if (prev <= 1) {
          setStatus('expired')
          stopPolling()
          return 0
        }
        return prev - 1
      })
    }, 1000)

    return () => {
      if (countdownRef.current) clearInterval(countdownRef.current)
    }
  }, [status, stopPolling])

  // 初始化生成二维码；切换到其他登录方式时卸载并停止轮询
  useEffect(() => {
    generate()
    return () => stopPolling()
  }, [generate, stopPolling])

  return (
    <>
      <div
        style={{
          width: 200,
          height: 200,
          borderRadius: 'var(--radius-md)',
          background: '#fff',
          display: 'flex',
          alignItems: 'center',
          justifyContent: 'center',
          position: 'relative',
          overflow: 'hidden',
        }}
      >
        {status === 'loading' && (
          <Loader2 size={32} style={{ color: 'var(--color-primary)', animation: 'spin 1s linear infinite' }} />
        )}

        {(status === 'waiting' || status === 'scanned') && qrDataUrl && (
          <>
            <img src={qrDataUrl} alt="QR Code" style={{ width: 200, height: 200 }} />
            {status === 'scanned' && (
              <div
                style={{
                  position: 'absolute',
                  inset: 0,
                  background: 'rgba(255,255,255,0.85)',
                  display: 'flex',
                  flexDirection: 'column',
                  alignItems: 'center',
                  justifyContent: 'center',
                  gap: 8,
                }}
              >
                <Smartphone size={32} style={{ color: 'var(--color-primary)' }} />
                <span className="text-body" style={{ color: 'var(--color-primary)', fontWeight: 600 }}>
                  扫码成功
                </span>
                <span className="text-caption" style={{ color: 'var(--color-muted)' }}>
                  请在手机上确认登录
                </span>
              </div>
            )}
          </>
        )}

        {status === 'success' && (
          <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 8 }}>
            <CheckCircle2 size={40} style={{ color: '#52c41a' }} />
            <span className="text-body" style={{ color: '#52c41a', fontWeight: 600 }}>
              登录成功
            </span>
          </div>
        )}

        {(status === 'expired' || status === 'error') && (
          <div style={{ display: 'flex', flexDirection: 'column', alignItems: 'center', justifyContent: 'center', gap: 8, padding: 16 }}>
            {status === 'expired' ? (
              <>
                <AlertCircle size={40} style={{ color: 'var(--color-muted)' }} />
                <span className="text-body" style={{ color: 'var(--color-muted)' }}>
                  二维码已过期
                </span>
              </>
            ) : (
              <>
                <AlertCircle size={40} style={{ color: 'var(--color-destructive)' }} />
                <span className="text-caption" style={{ color: 'var(--color-destructive)', textAlign: 'center' }}>
                  {errorMsg || '生成二维码失败'}
                </span>
              </>
            )}
            <button
              onClick={generate}
              style={{
                marginTop: 4,
                padding: '6px 16px',
                borderRadius: 'var(--radius-sm)',
                background: 'var(--color-primary)',
                color: 'var(--color-on-primary)',
                border: 'none',
                fontSize: 13,
                fontWeight: 600,
                cursor: 'pointer',
                fontFamily: 'var(--font-body)',
                display: 'flex',
                alignItems: 'center',
                gap: 4,
              }}
            >
              <RefreshCw size={14} />
              刷新二维码
            </button>
          </div>
        )}
      </div>

      {status === 'waiting' && (
        <div style={{ textAlign: 'center' }}>
          <p className="text-body" style={{ color: 'var(--color-foreground)' }}>
            请使用 BiliBili App 扫码登录
          </p>
          <p className="text-caption" style={{ color: 'var(--color-muted)', marginTop: 4 }}>
            二维码有效期 {Math.floor(countdown / 60)}:{(countdown % 60).toString().padStart(2, '0')}
          </p>
        </div>
      )}

      <div style={{ display: 'flex', alignItems: 'center', gap: 6, color: 'var(--color-muted)' }}>
        <span className="text-caption">打开 BiliBili App → 我的 → 扫一扫</span>
      </div>
    </>
  )
}

// ===== 密码 / 短信登录共用 =====

type Notice = { tone: 'error' | 'info'; text: string } | null

interface FormPanelProps {
  onSuccess: () => void
  onSwitchTab: (tab: LoginTab) => void
}

function errorText(error: unknown, fallback: string) {
  return error instanceof Error && error.message ? error.message : fallback
}

// B站对异常环境会返回非 0 status（如需手机号二次验证），此时给出可执行的替代方案
function riskNotice(outcome: LoginOutcome): Notice {
  const message = (outcome.message || '本次登录需要进一步验证').replace(/[。.!！\s]+$/, '')
  return { tone: 'error', text: `${message}，可改用扫码登录` }
}

function LoginSuccess() {
  return (
    <div className="login-success">
      <CheckCircle2 size={40} style={{ color: '#52c41a' }} />
      <span className="text-body" style={{ color: '#52c41a', fontWeight: 600 }}>登录成功</span>
    </div>
  )
}

function NoticeLine({ notice, onSwitchTab }: { notice: Notice; onSwitchTab?: (tab: LoginTab) => void }) {
  if (!notice) return null
  return (
    <p className={`login-notice login-notice--${notice.tone}`} role={notice.tone === 'error' ? 'alert' : 'status'}>
      {notice.text}
      {notice.tone === 'error' && notice.text.includes('扫码登录') && onSwitchTab && (
        <button type="button" className="login-link" onClick={() => onSwitchTab('qr')}>去扫码</button>
      )}
    </p>
  )
}

// ===== 密码登录 =====

function PasswordLoginPanel({ onSuccess, onSwitchTab }: FormPanelProps) {
  const [username, setUsername] = useState('')
  const [password, setPassword] = useState('')
  const [showPassword, setShowPassword] = useState(false)
  const [busy, setBusy] = useState<'verifying' | 'submitting' | null>(null)
  const [notice, setNotice] = useState<Notice>(null)
  const [success, setSuccess] = useState(false)

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (busy) return
    if (!username.trim() || !password) {
      setNotice({ tone: 'error', text: '请输入账号和密码' })
      return
    }
    try {
      setBusy('verifying')
      setNotice({ tone: 'info', text: '请完成人机验证' })
      const captcha = await verifyHuman()
      setBusy('submitting')
      setNotice(null)
      const outcome = await loginWithPassword(username.trim(), password, captcha)
      if (outcome.ok) {
        setSuccess(true)
        setTimeout(onSuccess, 800)
      } else {
        setNotice(riskNotice(outcome))
      }
    } catch (error) {
      setNotice(error instanceof CaptchaCancelledError ? null : { tone: 'error', text: errorText(error, '登录失败，请稍后重试') })
    } finally {
      setBusy(null)
    }
  }

  if (success) return <LoginSuccess />

  return (
    <form className="login-form" onSubmit={submit}>
      <input
        className="login-input"
        type="text"
        value={username}
        onChange={(e) => setUsername(e.target.value)}
        placeholder="手机号 / 邮箱"
        autoComplete="username"
        autoFocus
      />
      <div className="login-field">
        <input
          className="login-input"
          type={showPassword ? 'text' : 'password'}
          value={password}
          onChange={(e) => setPassword(e.target.value)}
          placeholder="密码"
          autoComplete="current-password"
        />
        <button
          type="button"
          className="login-field__icon"
          aria-label={showPassword ? '隐藏密码' : '显示密码'}
          onClick={() => setShowPassword((v) => !v)}
        >
          {showPassword ? <EyeOff size={16} /> : <Eye size={16} />}
        </button>
      </div>
      <NoticeLine notice={notice} onSwitchTab={onSwitchTab} />
      <button type="submit" className="login-primary" disabled={Boolean(busy)}>
        {busy && <Loader2 size={16} style={{ animation: 'spin 1s linear infinite' }} />}
        {busy === 'verifying' ? '人机验证中…' : busy === 'submitting' ? '登录中…' : '登录'}
      </button>
      <p className="login-footnote">
        <ShieldCheck size={13} />
        密码经 B站公钥加密后提交，不在本地保存
      </p>
    </form>
  )
}

// ===== 短信登录 =====

const SMS_COOLDOWN = 60

function SmsLoginPanel({ onSuccess, onSwitchTab }: FormPanelProps) {
  const [countries, setCountries] = useState<Array<{ code: string; name: string }>>([{ code: '86', name: '中国大陆' }])
  const [cid, setCid] = useState('86')
  const [tel, setTel] = useState('')
  const [code, setCode] = useState('')
  const [captchaKey, setCaptchaKey] = useState('')
  const [cooldown, setCooldown] = useState(0)
  const [busy, setBusy] = useState<'verifying' | 'sending' | 'submitting' | null>(null)
  const [notice, setNotice] = useState<Notice>(null)
  const [success, setSuccess] = useState(false)
  const codeInputRef = useRef<HTMLInputElement>(null)

  useEffect(() => {
    let cancelled = false
    getSmsCountries()
      .then((list) => { if (!cancelled && list.length) setCountries(list) })
      .catch(() => { /* 拿不到列表时保留默认的 +86 */ })
    return () => { cancelled = true }
  }, [])

  useEffect(() => {
    if (cooldown <= 0) return
    const timer = setTimeout(() => setCooldown((c) => c - 1), 1000)
    return () => clearTimeout(timer)
  }, [cooldown])

  const sendCode = async () => {
    if (busy || cooldown > 0) return
    if (!/^\d{5,15}$/.test(tel.trim())) {
      setNotice({ tone: 'error', text: '请输入正确的手机号' })
      return
    }
    try {
      setBusy('verifying')
      setNotice({ tone: 'info', text: '请完成人机验证' })
      const captcha = await verifyHuman()
      setBusy('sending')
      const result = await sendSmsCode(cid, tel.trim(), captcha)
      setCaptchaKey(result.captchaKey)
      setCooldown(SMS_COOLDOWN)
      setNotice({ tone: 'info', text: '验证码已发送，请注意查收短信' })
      codeInputRef.current?.focus()
    } catch (error) {
      setNotice(error instanceof CaptchaCancelledError ? null : { tone: 'error', text: errorText(error, '发送验证码失败，请稍后重试') })
    } finally {
      setBusy(null)
    }
  }

  const submit = async (event: FormEvent) => {
    event.preventDefault()
    if (busy) return
    if (!captchaKey) {
      setNotice({ tone: 'error', text: '请先获取短信验证码' })
      return
    }
    if (!code.trim()) {
      setNotice({ tone: 'error', text: '请输入短信验证码' })
      return
    }
    try {
      setBusy('submitting')
      setNotice(null)
      const outcome = await loginWithSms(cid, tel.trim(), code.trim(), captchaKey)
      if (outcome.ok) {
        setSuccess(true)
        setTimeout(onSuccess, 800)
      } else {
        setNotice(riskNotice(outcome))
      }
    } catch (error) {
      setNotice({ tone: 'error', text: errorText(error, '登录失败，请稍后重试') })
    } finally {
      setBusy(null)
    }
  }

  if (success) return <LoginSuccess />

  const sendLabel = busy === 'verifying' || busy === 'sending'
    ? '发送中…'
    : cooldown > 0
      ? `${cooldown}s 后重发`
      : captchaKey ? '重新发送' : '获取验证码'

  return (
    <form className="login-form" onSubmit={submit}>
      <div className="login-row">
        <select
          className="login-input login-input--country"
          value={cid}
          onChange={(e) => setCid(e.target.value)}
          aria-label="国家/地区"
        >
          {countries.map((c) => (
            <option key={`${c.code}-${c.name}`} value={c.code}>+{c.code} {c.name}</option>
          ))}
        </select>
        <input
          className="login-input"
          type="tel"
          inputMode="numeric"
          value={tel}
          onChange={(e) => setTel(e.target.value.replace(/\D/g, ''))}
          placeholder="手机号"
          autoComplete="tel-national"
          autoFocus
        />
      </div>
      <div className="login-row">
        <input
          ref={codeInputRef}
          className="login-input"
          type="text"
          inputMode="numeric"
          value={code}
          onChange={(e) => setCode(e.target.value.replace(/\D/g, '').slice(0, 8))}
          placeholder="短信验证码"
          autoComplete="one-time-code"
        />
        <button
          type="button"
          className="login-secondary"
          onClick={sendCode}
          disabled={Boolean(busy) || cooldown > 0}
        >
          {sendLabel}
        </button>
      </div>
      <NoticeLine notice={notice} onSwitchTab={onSwitchTab} />
      <button type="submit" className="login-primary" disabled={Boolean(busy)}>
        {busy === 'submitting' && <Loader2 size={16} style={{ animation: 'spin 1s linear infinite' }} />}
        {busy === 'submitting' ? '登录中…' : '登录'}
      </button>
      <p className="login-footnote">
        <ShieldCheck size={13} />
        未注册的手机号验证后将由 B站自动注册
      </p>
    </form>
  )
}
