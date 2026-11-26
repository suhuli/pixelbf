use backupduck_pixel::{has_photo_date, write_photo_date};
use little_exif::{exif_tag::ExifTag, metadata::Metadata};
use std::{
    fs,
    sync::atomic::{AtomicU64, Ordering},
};
static SEQ: AtomicU64 = AtomicU64::new(0);
#[test]
fn heic_capture_date_roundtrips_without_touching_original_or_overwriting_output() {
    let root = std::env::temp_dir().join(format!(
        "backupduck-date-{}-{}",
        std::process::id(),
        SEQ.fetch_add(1, Ordering::Relaxed)
    ));
    fs::create_dir_all(&root).unwrap();
    let source = root.join("source.heic");
    let blob = root.join("extensionless-blob");
    let output = root.join("dated.heic");
    let dated_blob = root.join("dated-extensionless-blob");
    let bytes = include_bytes!("fixtures/date.heic");
    fs::write(&source, bytes).unwrap();
    fs::write(&blob, bytes).unwrap();
    assert!(!has_photo_date(&source, "heic").unwrap());
    assert!(!has_photo_date(&blob, "heic").unwrap());
    let date = "2026:08:15 02:41:41";
    assert!(write_photo_date(&source, &source, date, 0).is_err());
    assert!(write_photo_date(&source, &output, "invalid", 0).is_err());
    assert!(!output.exists());
    write_photo_date(&source, &output, date, 345).unwrap();
    assert!(has_photo_date(&output, "heic").unwrap());
    fs::copy(&output, &dated_blob).unwrap();
    assert!(has_photo_date(&dated_blob, "heic").unwrap());
    let metadata = Metadata::new_from_path(&output).unwrap();
    assert!(
        matches!(metadata.get_tag(&ExifTag::DateTimeOriginal(String::new())).next(), Some(ExifTag::DateTimeOriginal(v)) if v == date)
    );
    assert!(
        matches!(metadata.get_tag(&ExifTag::OffsetTimeOriginal(String::new())).next(), Some(ExifTag::OffsetTimeOriginal(v)) if v == "+00:00")
    );
    assert!(
        matches!(metadata.get_tag(&ExifTag::SubSecTimeOriginal(String::new())).next(), Some(ExifTag::SubSecTimeOriginal(v)) if v == "345")
    );
    let before = fs::read(&output).unwrap();
    assert!(write_photo_date(&source, &output, date, 0).is_err());
    assert_eq!(fs::read(&output).unwrap(), before);
    assert_eq!(fs::read(&source).unwrap(), bytes);
    fs::remove_dir_all(root).unwrap();
}
