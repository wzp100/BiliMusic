pub mod bilibili;
pub mod qqmusic;
use crate::*;
#[derive(Clone)]
pub struct OptionData {
    pub candidate: Candidate,
    pub url: String,
}
