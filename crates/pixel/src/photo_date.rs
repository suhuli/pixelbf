//! Date metadata belongs to the delivery copy, never to the received original.
use backupduck_core::{Error, Result};
use little_exif::{exif_tag::ExifTag, filetype::FileExtension, metadata::Metadata};
use std::{fs, path::Path};

fn valid_exif_date(date: &str) -> bool {
    date.len() == 19
        && date.bytes().enumerate().all(|(i, b)| match i {
            4 | 7 | 13 | 16 => b == b':',
            10 => b == b' ',
            _ => b.is_ascii_digit(),
        })
        && date != "0000:00:00 00:00:00"
}

fn is_missing_exif(error: &std::io::Error) -> bool {
    // little_exif 0.6.23 distinguishes absent metadata from malformed
    // metadata with these exact errors. Never discard a parse failure.
    matches!(
        error.to_string().as_str(),
        "No EXIF item found!" | "No EXIF data found!" | "No metadata found!"
    )
}

/// Check whether the source image already carries a valid EXIF DateTimeOriginal.
/// Uses little_exif directly so Android 8.1 (API 27) can inspect HEIC/HEIF
/// blobs without androidx.exifinterface's API 28+ HEIF restriction.
pub fn has_photo_date(source: &Path, extension: &str) -> Result<bool> {
    let file_type = match extension {
        "heic" | "heif" => FileExtension::HEIF,
        "jpg" | "jpeg" => FileExtension::JPEG,
        "png" => FileExtension::PNG {
            as_zTXt_chunk: true,
        },
        _ => return Err(Error::Unsupported("photo date metadata".into())),
    };
    if source.metadata()?.len() > 64 << 20 {
        return Err(Error::Unsupported("photo date metadata".into()));
    }
    let bytes = fs::read(source)?;
    match Metadata::new_from_vec(&bytes, file_type) {
        Ok(metadata) => Ok(matches!(
            metadata
                .get_tag(&ExifTag::DateTimeOriginal(String::new()))
                .next(),
            Some(ExifTag::DateTimeOriginal(value))
                if valid_exif_date(value.trim_end_matches('\0').trim())
        )),
        Err(error) if is_missing_exif(&error) => Ok(false),
        Err(error) => Err(error.into()),
    }
}

pub fn write_photo_date(source: &Path, output: &Path, date: &str, subsecond: u16) -> Result<()> {
    if subsecond > 999 || !valid_exif_date(date) || source == output || output.exists() {
        return Err(Error::Invalid("photo date destination".into()));
    }
    if !matches!(
        output.extension().and_then(|s| s.to_str()),
        Some("heic" | "heif" | "jpg" | "png")
    ) || source.metadata()?.len() > 64 << 20
    {
        return Err(Error::Unsupported("photo date metadata".into()));
    }
    // The caller only requests this when the original capture date is absent.
    // Reading and writing containers does not decode/re-encode image pixels.
    fs::copy(source, output)?;
    let result = (|| {
        let mut metadata = match Metadata::new_from_path(output) {
            Ok(value) => value,
            Err(error) if is_missing_exif(&error) => Metadata::new(),
            Err(error) => return Err(error.into()),
        };
        let subsec = format!("{subsecond:03}");
        metadata.set_tag(ExifTag::DateTimeOriginal(date.into()));
        metadata.set_tag(ExifTag::SubSecTimeOriginal(subsec.clone()));
        metadata.set_tag(ExifTag::SubSecTimeDigitized(subsec.clone()));
        metadata.set_tag(ExifTag::OffsetTimeOriginal("+00:00".into()));
        metadata.set_tag(ExifTag::CreateDate(date.into()));
        metadata.set_tag(ExifTag::OffsetTimeDigitized("+00:00".into()));
        metadata.write_to_file(output)?;
        let reread = Metadata::new_from_path(output)?;
        let has_date = matches!(
            reread
                .get_tag(&ExifTag::DateTimeOriginal(String::new()))
                .next(),
            Some(ExifTag::DateTimeOriginal(value)) if value == date
        );
        let has_offset = matches!(
            reread
                .get_tag(&ExifTag::OffsetTimeOriginal(String::new()))
                .next(),
            Some(ExifTag::OffsetTimeOriginal(value)) if value == "+00:00"
        );
        let has_subsec = matches!(
            reread
                .get_tag(&ExifTag::SubSecTimeOriginal(String::new()))
                .next(),
            Some(ExifTag::SubSecTimeOriginal(value)) if value == subsec.as_str()
        );
        if !has_date || !has_offset || !has_subsec {
            return Err(Error::Integrity);
        }
        Ok(())
    })();
    if result.is_err() {
        let _ = fs::remove_file(output);
    }
    result
}
