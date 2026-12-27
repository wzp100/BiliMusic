use crate::model::{ErrorKind, Failure};
pub type Result<T> = std::result::Result<T, Error>;

#[derive(Debug, thiserror::Error)]
pub enum Error {
    #[error("{0}")]
    Invalid(&'static str),
    #[error("网络连接失败")]
    Network,
    #[error("请先登录或更新登录状态")]
    Session,
    #[error("账号需要验证")]
    Verification,
    #[error("请求过于频繁，请稍后重试")]
    RateLimited,
    #[error("没有访问权限")]
    Access,
    #[error("服务返回错误 ({0})")]
    Remote(i64),
    #[error("服务响应格式异常")]
    Response,
    #[error("同步冲突，请重试")]
    Conflict,
    #[error("无法播放该音源")]
    Playback,
    #[error("文件操作失败 ({0})")]
    Io(#[from] std::io::Error),
    #[error("数据库操作失败 ({0})")]
    Database(#[from] rusqlite::Error),
    #[error("数据格式无效 ({0})")]
    Json(#[from] serde_json::Error),
    #[error("任务已取消")]
    Cancelled,
    #[error("核心已关闭")]
    Closed,
}
impl From<reqwest::Error> for Error {
    fn from(e: reqwest::Error) -> Self {
        if e.is_decode() {
            Self::Response
        } else {
            Self::Network
        }
    }
}
impl From<Error> for Failure {
    fn from(e: Error) -> Self {
        let code = match e {
            Error::Invalid(_) | Error::Json(_) => ErrorKind::Invalid,
            Error::Network => ErrorKind::Network,
            Error::Access => ErrorKind::Access,
            Error::Session => ErrorKind::Session,
            Error::Verification => ErrorKind::Verification,
            Error::RateLimited => ErrorKind::RateLimited,
            Error::Remote(_) | Error::Response => ErrorKind::Remote,
            Error::Conflict => ErrorKind::Conflict,
            Error::Playback => ErrorKind::Playback,
            Error::Io(_) | Error::Database(_) => ErrorKind::Storage,
            Error::Cancelled => ErrorKind::Cancelled,
            Error::Closed => ErrorKind::Closed,
        };
        Self {
            code,
            message: e.to_string(),
        }
    }
}
