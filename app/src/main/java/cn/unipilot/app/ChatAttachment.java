package cn.unipilot.app;

import android.content.Context;
import android.content.Intent;
import android.graphics.*;
import android.net.Uri;
import androidx.exifinterface.media.ExifInterface;
import java.io.*;

/** Decode locally, bound memory and discard EXIF before an explicit send. */
final class ChatAttachment {
  static final int FILE = 832, IMAGE = 833, PLAN = 834, OCR = 835, EXCERPT = 836;

  private ChatAttachment() {}

  static Intent picker(int which) {
    Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE);
    if (which == IMAGE) return i.setType("image/*");
    if (which == OCR)
      return i.setType("*/*")
          .putExtra(Intent.EXTRA_MIME_TYPES, new String[] {"image/*", "application/pdf"});
    return i.setType("*/*")
        .putExtra(
            Intent.EXTRA_MIME_TYPES,
            new String[] {
              "text/*",
              "application/pdf",
              "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
              "application/ics",
              "application/csv",
              "application/vnd.ms-excel",
              "application/octet-stream"
            });
  }

  static final class Picture {
    final byte[] jpeg;
    final Bitmap image;

    Picture(Bitmap image, byte[] jpeg) {
      this.jpeg = jpeg;
      this.image = image;
    }
  }

  static Picture read(Context context, Uri uri) throws IOException {
    if (uri == null || !"content".equals(uri.getScheme())) throw new IOException("请从相册选择图片");
    try (InputStream input = context.getContentResolver().openInputStream(uri)) {
      if (input == null) throw new IOException("图片不可用");
      return decode(StudyFiles.read(input, 16 * 1024 * 1024));
    }
  }

  static Bitmap decodeBitmap(byte[] data) throws IOException {
    BitmapFactory.Options o = new BitmapFactory.Options();
    o.inJustDecodeBounds = true;
    BitmapFactory.decodeByteArray(data, 0, data.length, o);
    if (o.outWidth <= 0 || o.outHeight <= 0) throw new IOException("图片无法读取，请选择 JPG 或 PNG");
    o.inJustDecodeBounds = false;
    o.inSampleSize = 1;
    while (Math.max(o.outWidth, o.outHeight) / o.inSampleSize > 2048) o.inSampleSize *= 2;
    Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length, o);
    if (raw == null) throw new IOException("请换一张图片");
    Matrix rotate = new Matrix();
    try {
      int orientation =
          new ExifInterface(new ByteArrayInputStream(data))
              .getAttributeInt(ExifInterface.TAG_ORIENTATION, 1);
      if (orientation == 3 || orientation == 4) rotate.setRotate(180);
      if (orientation == 5 || orientation == 6) rotate.setRotate(90);
      if (orientation == 7 || orientation == 8) rotate.setRotate(270);
      if (orientation == 2 || orientation == 4 || orientation == 5 || orientation == 7)
        rotate.postScale(-1, 1);
    } catch (IOException ignored) {
      /* Optional EXIF metadata. */
    }
    Bitmap display = Bitmap.createBitmap(raw, 0, 0, raw.getWidth(), raw.getHeight(), rotate, true);
    if (display != raw) raw.recycle();
    if (display.hasAlpha()) {
      Bitmap opaque =
          Bitmap.createBitmap(display.getWidth(), display.getHeight(), Bitmap.Config.ARGB_8888);
      Canvas canvas = new Canvas(opaque);
      canvas.drawColor(Color.WHITE);
      canvas.drawBitmap(display, 0, 0, null);
      display.recycle();
      display = opaque;
    }
    return display;
  }

  static Picture decode(byte[] data) throws IOException {
    Bitmap display = decodeBitmap(data);
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    if (!display.compress(Bitmap.CompressFormat.JPEG, 86, out) || out.size() > 4 * 1024 * 1024)
      throw new IOException("请裁剪图片后重试");
    return new Picture(display, out.toByteArray());
  }
}
