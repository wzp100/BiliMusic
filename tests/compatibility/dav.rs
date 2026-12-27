use super::*;
use bilimusic_core::sync::dav::WebDav;
use std::{
    io::{BufRead, BufReader, Read, Write},
    net::TcpListener,
    thread,
};

struct Step {
    verb: &'static str,
    status: u16,
    tag: &'static str,
    body: &'static str,
    condition: &'static str,
}
fn step(
    verb: &'static str,
    status: u16,
    tag: &'static str,
    body: &'static str,
    condition: &'static str,
) -> Step {
    Step {
        verb,
        status,
        tag,
        body,
        condition,
    }
}
fn server(steps: Vec<Step>) -> (WebDav, thread::JoinHandle<Vec<Payload>>) {
    let listener = TcpListener::bind(("127.0.0.1", 0)).unwrap();
    let url = format!("http://{}/root/", listener.local_addr().unwrap());
    let handle = thread::spawn(move || {
        let mut payloads = vec![];
        for s in steps {
            let mut stream = listener.accept().unwrap().0;
            let mut reader = BufReader::new(&stream);
            let mut first = String::new();
            reader.read_line(&mut first).unwrap();
            let path = match s.verb {
                "PROPFIND" => "/root/",
                "MKCOL" => "/root/bilimusic/",
                _ => "/root/bilimusic/sync.json",
            };
            assert_eq!(first, format!("{} {path} HTTP/1.1\r\n", s.verb));
            let mut headers = String::new();
            while !headers.ends_with("\r\n\r\n") {
                assert_ne!(reader.read_line(&mut headers).unwrap(), 0);
            }
            let headers = headers.to_ascii_lowercase();
            assert!(headers.contains("authorization: basic "));
            assert!(headers.contains(s.condition));
            if s.verb == "PUT" {
                let length: usize = headers
                    .lines()
                    .find_map(|l| l.strip_prefix("content-length: "))
                    .unwrap()
                    .parse()
                    .unwrap();
                let mut body = vec![0; length];
                reader.read_exact(&mut body).unwrap();
                payloads.push(Payload::parse(&body).unwrap());
            }
            let etag = if s.tag.is_empty() {
                String::new()
            } else {
                format!("ETag: {}\r\n", s.tag)
            };
            write!(
                stream,
                "HTTP/1.1 {} DAV\r\n{etag}Content-Length: {}\r\nConnection: close\r\n\r\n{}",
                s.status,
                s.body.len(),
                s.body
            )
            .unwrap();
        }
        payloads
    });
    (WebDav::new(&url, "test", "fixture").unwrap(), handle)
}
fn local() -> Payload {
    Payload::new(
        "here",
        vec![],
        vec![Track {
            id: "here".into(),
            ..Default::default()
        }],
        vec![],
        vec![],
    )
}
#[tokio::test]
async fn sync_webdav() {
    let (dav, handle) = server(vec![
        step("PROPFIND", 207, "", "", "depth: 0"),
        step("GET", 404, "", "", ""),
        step("MKCOL", 201, "", "", ""),
        step("PUT", 412, "", "", "if-none-match: *"),
        step("GET", 200, "\"two\"", SYNC, ""),
        step("MKCOL", 405, "", "", ""),
        step("PUT", 200, "", "", "if-match: \"two\""),
    ]);
    dav.run(SyncMode::Test, local()).await.unwrap();
    let result = dav.run(SyncMode::Merge, local()).await.unwrap().unwrap();
    let bodies = handle.join().unwrap();
    assert_eq!(bodies.len(), 2);
    assert_eq!(bodies[0].favorites.len(), 1);
    assert_eq!(bodies[1].favorites.len(), 2);
    assert_eq!(result, bodies[1]);
}
#[tokio::test]
async fn no_write_after_invalid_or_unversioned_remote() {
    for body in ["{", "{}", SYNC] {
        let (dav, handle) = server(vec![step("GET", 200, "", body, "")]);
        let result = dav.run(SyncMode::Merge, local()).await;
        assert!(matches!(result, Err(Error::Invalid(_) | Error::Json(_))));
        assert!(handle.join().unwrap().is_empty());
    }
}
#[tokio::test]
async fn ambiguous_entity_tags_and_partial_reads_never_authorize_a_merge() {
    for (status, tag) in [
        (200, "*"),
        (200, "one"),
        (200, "W/\"one\""),
        (200, "\"one\", \"two\""),
        (200, "\"one\"\r\nETag: \"two\""),
        (200, "\"contains whitespace\""),
        (206, "\"partial\""),
    ] {
        let (dav, handle) = server(vec![step("GET", status, tag, SYNC, "")]);
        let result = dav.run(SyncMode::Merge, local()).await;
        assert!(matches!(result, Err(Error::Invalid(_))), "{tag}");
        assert!(handle.join().unwrap().is_empty());
    }
}

#[tokio::test]
async fn quoted_comma_is_part_of_the_entity_tag() {
    let (dav, handle) = server(vec![
        step("GET", 200, "\"opaque,tag\"", SYNC, ""),
        step("MKCOL", 405, "", "", ""),
        step("PUT", 204, "", "", "if-match: \"opaque,tag\""),
    ]);
    let payload = dav.run(SyncMode::Merge, local()).await.unwrap().unwrap();
    assert_eq!(handle.join().unwrap(), vec![payload]);
}

#[tokio::test]
async fn conflict_stops_after_three_attempts() {
    let steps = (0..3)
        .flat_map(|_| {
            [
                step("GET", 200, "\"one\"", SYNC, ""),
                step("MKCOL", 405, "", "", ""),
                step("PUT", 412, "", "", "if-match: \"one\""),
            ]
        })
        .collect();
    let (dav, handle) = server(steps);
    assert!(matches!(
        dav.run(SyncMode::Merge, local()).await,
        Err(Error::Conflict)
    ));
    assert_eq!(handle.join().unwrap().len(), 3);
}
#[test]
fn sync_configure() {
    assert!(WebDav::new("http://unsafe.example.com", "a", "b").is_err());
    assert!(WebDav::new("https://user@example.com", "a", "b").is_err());
    assert!(WebDav::new("example.com/dav/", "a", "b").is_ok());
    assert!(WebDav::new("example.com:8443/dav/", "a", "b").is_ok());
    assert!(WebDav::new("https://example.com", " ", "b").is_err());
    assert!(WebDav::new("https://example.com", "name:password", "b").is_err());
    for address in [
        "https://",
        "http://",
        "https:/example.com",
        "https:///example.com",
        "https://example.com\n.other.com",
    ] {
        assert!(WebDav::new(address, "a", "b").is_err(), "{address}");
    }
}
