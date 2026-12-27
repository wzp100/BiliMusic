//! Two-phase moves. A cancelled copy or failed transaction discards only
//! newly created targets. Old files stay in place until all rows commit.
use super::*;

#[derive(Default)]
pub(crate) struct Move {
    copies: Vec<(PathBuf, PathBuf, Download)>,
    committed: bool,
}
impl Drop for Move {
    fn drop(&mut self) {
        if !self.committed {
            for (_, dest, _) in &self.copies {
                let _ = std::fs::remove_file(dest);
            }
        }
    }
}
impl Move {
    pub(crate) async fn prepare(root: &Path, dir: &Path, items: Vec<Download>) -> Result<Self> {
        fs::create_dir_all(dir).await?;
        let dir = fs::canonicalize(dir).await?;
        let mut plan = Self::default();
        for mut item in items {
            let src = path(&item, root).ok_or(Error::Invalid("离线文件名无效"))?;
            if !src.symlink_metadata()?.is_file() || offline(&item, root).is_none() {
                return Err(Error::Invalid("源文件缺失或大小不符，迁移已取消"));
            }
            let dest = dir.join(&item.file_name);
            if fs::canonicalize(&src).await? == dest {
                continue;
            }
            let mut input = fs::File::open(&src).await?;
            let mut output = fs::File::create_new(&dest)
                .await
                .map_err(|_| Error::Invalid("目标目录有同名文件或不可写"))?;
            item.directory = dir.to_string_lossy().to_string();
            let expected = item.file_size;
            plan.copies.push((src, dest, item));
            let count = tokio::io::copy(&mut input, &mut output).await?;
            output.sync_all().await?;
            if count == 0 || expected > 0 && count != expected as u64 {
                return Err(Error::Invalid("迁移文件大小不符"));
            }
        }
        Ok(plan)
    }
    pub(crate) fn commit(mut self, store: &storage::Store) -> Result<(usize, usize)> {
        let items = self.copies.iter().map(|(_, _, item)| item);
        store.commit_moves(items)?;
        self.committed = true;
        let mut retained = 0;
        for (old, _, _) in &self.copies {
            if std::fs::remove_file(old).is_err() {
                retained += 1;
            }
        }
        Ok((self.copies.len(), retained))
    }
}
