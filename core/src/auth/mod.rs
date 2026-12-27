//! Authentication lives in a per-attempt session. A cancelled attempt owns no live
//! cookies. Only the opaque, versioned vault document is ever sent to secure storage.
use crate::{api::*, network::Api, *};
use base64::{engine::general_purpose::STANDARD, Engine};
use rsa::{pkcs8::DecodePublicKey, Pkcs1v15Encrypt, RsaPublicKey};
use serde::{Deserialize, Serialize};
use serde_json::Value;
use std::time::Duration;

#[derive(Clone, Default, Serialize, Deserialize)]
#[serde(default)]
pub struct Vault {
    pub cookies: String,
    pub dav_url: String,
    pub dav_user: String,
    pub dav_password: String,
}
impl Vault {
    /// Only accept the old Apple config on the secure-storage channel. A
    /// playlist or library file must never replace credentials or endpoints.
    pub fn open(document: &str) -> Result<Self> {
        if document.is_empty() {
            return Ok(Self::default());
        }
        let invalid = || Error::Invalid("无法读取系统安全存储");
        let raw: Value = serde_json::from_str(document).map_err(|_| invalid())?;
        let mut vault: Self = serde_json::from_value(raw.clone()).map_err(|_| invalid())?;
        if let Some(data) = raw.get("legacy_apple_config").and_then(Value::as_str) {
            let apple: Value = serde_json::from_str(data).map_err(|_| invalid())?;
            vault.dav_url = apple["url"].as_str().unwrap_or_default().trim().to_owned();
            vault.dav_user = apple["username"].as_str().unwrap_or_default().to_owned();
            if vault.dav_password.is_empty() {
                vault.dav_password = apple["password"].as_str().unwrap_or_default().to_owned();
            }
        }
        Ok(vault)
    }
}
#[derive(Clone, Default)]
pub struct Login {
    pub state: AuthState,
    token: String,
    challenge: String,
    validate: String,
    seccode: String,
    country: String,
    phone: String,
    sms_key: String,
}
#[derive(Clone)]
pub struct Session {
    pub api: Api,
    pub login: Login,
}

pub fn nav(data: &Value) -> Result<AuthState> {
    if data["code"] == -101 {
        return Ok(AuthState::default());
    }
    let v = crate::network::data(data.clone())?;
    if v["isLogin"] != true {
        return Ok(AuthState::default());
    }
    Ok(AuthState {
        phase: LoginPhase::SignedIn,
        mid: required(&v["mid"])?,
        name: required(&v["uname"])?,
        face: crate::discover::image(&v["face"]),
        ..Default::default()
    })
}
pub fn qr(data: &str) -> Result<Vec<String>> {
    let code = qrcode::QrCode::new(data.as_bytes()).map_err(|_| Error::Response)?;
    let w = code.width();
    Ok(code
        .to_colors()
        .chunks(w)
        .map(|row| {
            row.iter()
                .map(|c| if *c == qrcode::Color::Dark { '1' } else { '0' })
                .collect()
        })
        .collect())
}
pub fn poll_phase(code: i64) -> Result<LoginPhase> {
    match code {
        86101 => Ok(LoginPhase::Waiting),
        86090 => Ok(LoginPhase::Scanned),
        86038 => Ok(LoginPhase::Expired),
        0 => Ok(LoginPhase::SignedIn),
        _ => Err(Error::Remote(code)),
    }
}

fn safe(s: &str) -> bool {
    !s.is_empty()
        && s.len() <= 1024
        && s.bytes()
            .all(|b| b.is_ascii_alphanumeric() || matches!(b, b'-' | b'_' | b'|' | b'.'))
}

impl Login {
    fn captcha(data: &Value) -> Result<Self> {
        let gt = required(&data["geetest"]["gt"])?;
        let challenge = required(&data["geetest"]["challenge"])?;
        if !safe(&gt) || !safe(&challenge) {
            return Err(Error::Response);
        }
        let token = required(&data["token"])?;
        // Only validated challenge identifiers are interpolated. The WebView is
        // restricted to this consent-driven human verification step.
        let html = format!(
            r#"<!doctype html><html lang="zh"><meta name="viewport" content="width=device-width,initial-scale=1">
        <body><div id="verify">请完成人机验证</div><script src="https://static.geetest.com/static/tools/gt.js"></script>
        <script>initGeetest({{gt:'{gt}',challenge:'{challenge}',offline:false,new_captcha:true,product:'embed',https:true}},function(c){{
          c.appendTo('#verify');c.onSuccess(function(){{const r=c.getValidate();
          location.href='bilimusic-verify://success?'+new URLSearchParams(r).toString();}});
        }});</script></body></html>"#
        );
        Ok(Self {
            token,
            challenge,
            state: AuthState {
                phase: LoginPhase::Captcha,
                challenge: html,
                ..Default::default()
            },
            ..Default::default()
        })
    }
    pub fn verify(&mut self, challenge: String, validate: String, seccode: String) -> Result<()> {
        if self.state.phase != LoginPhase::Captcha
            || self.token.is_empty()
            || !safe(&challenge)
            || !safe(&validate)
            || !safe(&seccode)
        {
            return Err(Error::Verification);
        }
        self.challenge = challenge;
        self.validate = validate;
        self.seccode = seccode;
        self.state.challenge.clear();
        Ok(())
    }
    fn proof(&self) -> Result<Vec<(&str, &str)>> {
        if self.validate.is_empty() || self.token.is_empty() {
            return Err(Error::Verification);
        }
        Ok(vec![
            ("token", &self.token),
            ("challenge", &self.challenge),
            ("validate", &self.validate),
            ("seccode", &self.seccode),
            ("source", "main_web"),
        ])
    }
}
impl Session {
    pub async fn perform(mut self, cmd: Command, update: impl Fn(AuthState)) -> Result<Self> {
        let a = &self.api;
        match cmd {
            Command::LoginQr => {
                let data = a.passport("web/qrcode/generate", &[], false).await?;
                let key = required(&data["qrcode_key"])?;
                let mut state = AuthState {
                    phase: LoginPhase::Waiting,
                    qr: qr(&required(&data["url"])?)?,
                    ..Default::default()
                };
                update(state.clone());
                let deadline = tokio::time::Instant::now() + Duration::from_secs(180);
                loop {
                    tokio::time::sleep(Duration::from_secs(2)).await;
                    let phase = if tokio::time::Instant::now() >= deadline {
                        LoginPhase::Expired
                    } else {
                        let data = a
                            .passport("web/qrcode/poll", &[("qrcode_key", &key)], false)
                            .await?;
                        poll_phase(data["code"].as_i64().ok_or(Error::Response)?)?
                    };
                    if phase == LoginPhase::SignedIn {
                        break;
                    }
                    if phase == LoginPhase::Expired {
                        self.login = Login {
                            state: AuthState {
                                phase,
                                ..Default::default()
                            },
                            ..Default::default()
                        };
                        return Ok(self);
                    }
                    if state.phase != phase {
                        state.phase = phase;
                        update(state.clone());
                    }
                }
            }
            Command::BeginVerification => {
                let data = a
                    .passport("captcha", &[("source", "main_web")], false)
                    .await?;
                self.login = Login::captcha(&data)?;
                #[cfg(all(debug_assertions, feature = "test-transport"))]
                if a.fixture_root.is_some() {
                    // Keep offline UI tests from requesting third-party scripts.
                    self.login.state.challenge = "<html><body>请完成人机验证</body></html>".into();
                }
                return Ok(self);
            }
            Command::SendSms { country, phone } => {
                if !(1..=4).contains(&country.len())
                    || !(5..=16).contains(&phone.len())
                    || !country
                        .bytes()
                        .chain(phone.bytes())
                        .all(|b| b.is_ascii_digit())
                {
                    return Err(Error::Invalid("请检查国家区号和手机号"));
                }
                let mut params = self.login.proof()?;
                params.extend([("cid", country.as_str()), ("tel", phone.as_str())]);
                let data = a.passport("web/sms/send", &params, true).await?;
                self.login = Login {
                    country,
                    phone,
                    sms_key: required(&data["captcha_key"])?,
                    state: AuthState {
                        phase: LoginPhase::CodeSent,
                        ..Default::default()
                    },
                    ..Default::default()
                };
                return Ok(self);
            }
            Command::LoginSms { code } => {
                if self.login.sms_key.is_empty() || code.is_empty() {
                    return Err(Error::Invalid("请先获取短信验证码"));
                }
                let data = a
                    .passport(
                        "web/login/sms",
                        &[
                            ("cid", &self.login.country),
                            ("tel", &self.login.phone),
                            ("code", &code),
                            ("source", "main_web"),
                            ("captcha_key", &self.login.sms_key),
                        ],
                        true,
                    )
                    .await?;
                if let Some(redirect) = redirect(&data)? {
                    self.login = redirect;
                    return Ok(self);
                }
            }
            Command::LoginPassword { username, password } => {
                if username.is_empty() || password.is_empty() {
                    return Err(Error::Invalid("请输入账号和密码"));
                }
                let mut params = self.login.proof()?;
                let key = a.passport("web/key", &[], false).await?;
                let public = RsaPublicKey::from_public_key_pem(&required(&key["key"])?)
                    .map_err(|_| Error::Response)?;
                let input = required(&key["hash"])? + &password;
                let encrypted = STANDARD.encode(
                    public
                        .encrypt(&mut rand::rngs::OsRng, Pkcs1v15Encrypt, input.as_bytes())
                        .map_err(|_| Error::Invalid("无法提交密码"))?,
                );
                params.extend([
                    ("username", username.as_str()),
                    ("password", encrypted.as_str()),
                    ("keep", "1"),
                ]);
                let data = a.passport("web/login", &params, true).await?;
                if let Some(redirect) = redirect(&data)? {
                    self.login = redirect;
                    return Ok(self);
                }
            }
            Command::RefreshSession => {}
            _ => return Err(Error::Invalid("不是登录命令")),
        }
        let state = nav(&a.raw("/x/web-interface/nav", &[]).await?)?;
        self.login = Login {
            state,
            ..Default::default()
        };
        Ok(self)
    }
}

fn redirect(data: &Value) -> Result<Option<Login>> {
    if data["status"].as_i64().unwrap_or_default() == 0 {
        return Ok(None);
    }
    let url = required(&data["url"])?;
    let parsed = url::Url::parse(&url).map_err(|_| Error::Response)?;
    if parsed.scheme() != "https"
        || !parsed
            .host_str()
            .is_some_and(|h| h.ends_with(".bilibili.com"))
    {
        return Err(Error::Access);
    }
    Ok(Some(Login {
        state: AuthState {
            phase: LoginPhase::Captcha,
            verification_url: url,
            ..Default::default()
        },
        ..Default::default()
    }))
}
