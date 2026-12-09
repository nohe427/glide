package com.bumptech.glide.load.resource.bitmap;

import static com.google.common.truth.Truth.assertThat;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;

import androidx.annotation.NonNull;
import com.bumptech.glide.load.ImageHeaderParser;
import com.bumptech.glide.load.ImageHeaderParser.ImageType;
import com.bumptech.glide.load.engine.bitmap_recycle.ArrayPool;
import com.bumptech.glide.load.engine.bitmap_recycle.LruArrayPool;
import com.bumptech.glide.testutil.GlideLoggerRule;
import com.bumptech.glide.testutil.TestResourceUtil;
import com.google.common.io.ByteStreams;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.util.Arrays;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public class DefaultImageHeaderParserTest {
  @Rule public final GlideLoggerRule glideLoggerRule = new GlideLoggerRule();

  private static final byte[] PNG_HEADER_WITH_IHDR_CHUNK =
      new byte[] {
        (byte) 0x89,
        0x50,
        0x4e,
        0x47,
        0xd,
        0xa,
        0x1a,
        0xa,
        0x0,
        0x0,
        0x0,
        0xd,
        0x49,
        0x48,
        0x44,
        0x52,
        0x0,
        0x0,
        0x1,
        (byte) 0x90,
        0x0,
        0x0,
        0x1,
        0x2c,
        0x8,
        0x6
      };

  private ArrayPool byteArrayPool;

  @Before
  public void setUp() {
    byteArrayPool = new LruArrayPool();
  }

  @Test
  public void canParsePngType() throws IOException {
    // PNG magic number from: http://en.wikipedia.org/wiki/Portable_Network_Graphics.
    byte[] data = new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a};
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.PNG, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.PNG, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParsePngWithAlpha() throws IOException {
    for (int i = 3; i <= 6; i++) {
      byte[] pngHeaderWithIhdrChunk = generatePngHeaderWithIhdr(i);
      runTest(
          pngHeaderWithIhdrChunk,
          new ParserTestCase() {
            @Override
            public void run(
                DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
                throws IOException {
              assertEquals(ImageType.PNG_A, parser.getType(is));
            }

            @Override
            public void run(
                DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
                throws IOException {
              assertEquals(ImageType.PNG_A, parser.getType(byteBuffer));
            }
          });
    }
  }

  @Test
  public void canParsePngWithoutAlpha() throws IOException {
    for (int i = 0; i < 3; i++) {
      byte[] pngHeaderWithIhdrChunk = generatePngHeaderWithIhdr(i);
      runTest(
          pngHeaderWithIhdrChunk,
          new ParserTestCase() {
            @Override
            public void run(
                DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
                throws IOException {
              assertEquals(ImageType.PNG, parser.getType(is));
            }

            @Override
            public void run(
                DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
                throws IOException {
              assertEquals(ImageType.PNG, parser.getType(byteBuffer));
            }
          });
    }
  }

  @Test
  public void canParseJpegType() throws IOException {
    byte[] data = new byte[] {(byte) 0xFF, (byte) 0xD8};
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.JPEG, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.JPEG, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseGifType() throws IOException {
    byte[] data = new byte[] {'G', 'I', 'F'};
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.GIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.GIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseLosslessWebpWithAlpha() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x4c, // Lossless
          0x30,
          0x50,
          0x00,
          0x00,
          0x2f, // Flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP_A, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP_A, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseLosslessWebpWithoutAlpha() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x4c, // Lossless
          0x30,
          0x50,
          0x00,
          0x00,
          0x00, // Flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseExtendedWebpWithAlpha() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x58, // Extended
          0x30,
          0x50,
          0x00,
          0x00,
          0x10, // flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP_A, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP_A, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseExtendedWebpWithoutAlpha() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x58, // Extended
          0x30,
          0x50,
          0x00,
          0x00,
          0x00, // flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.WEBP, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseExtendedWebpWithoutAlphaAndWithAnimation() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x58, // Extended
          0x30,
          0x50,
          0x00,
          0x00,
          0x02, // Flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_WEBP, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_WEBP, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseExtendedWebpWithAlphaAndAnimation() throws IOException {
    byte[] data =
        new byte[] {
          0x52,
          0x49,
          0x46,
          0x46,
          0x3c,
          0x50,
          0x00,
          0x00,
          0x57,
          0x45,
          0x42,
          0x50,
          0x56,
          0x50,
          0x38,
          0x58, // Extended
          0x30,
          0x50,
          0x00,
          0x00,
          (byte) 0x12, // Flags
          (byte) 0xef,
          (byte) 0x80,
          0x15,
          0x10,
          (byte) 0x8d,
          0x30,
          0x68,
          0x1b,
          (byte) 0xc9,
          (byte) 0x91,
          (byte) 0xb2
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_WEBP, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_WEBP, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseRealAnimatedWebpFile() throws IOException {
    byte[] data =
        ByteStreams.toByteArray(TestResourceUtil.openResource(getClass(), "animated_webp.webp"));
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertThat(parser.getType(is)).isEqualTo(ImageType.ANIMATED_WEBP);
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertThat(parser.getType(byteBuffer)).isEqualTo(ImageType.ANIMATED_WEBP);
          }
        });
  }

  @Test
  public void canParseAvifMajorBrand() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x1C,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // avif (major brand).
          0x61,
          0x76,
          0x69,
          0x66,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // other minor brands (mif1, miaf, MA1B).
          0x6d,
          0x69,
          0x66,
          0x31,
          0x6d,
          0x69,
          0x61,
          0x66,
          0x4d,
          0x41,
          0x31,
          0x42
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.AVIF, parser.getType(byteBuffer));
          }
        });
    // Change the major brand from 'avif' to 'avis'. Now, the expected output is ANIMATED_AVIF.
    data[11] = 0x73;
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseAvifMinorBrand() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x1C,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // mif1 (major brand).
          0x6d,
          0x69,
          0x66,
          0x31,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // other minor brands (miaf, avif, MA1B).
          0x6d,
          0x69,
          0x61,
          0x66,
          0x61,
          0x76,
          0x69,
          0x66,
          0x4d,
          0x41,
          0x31,
          0x42
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.AVIF, parser.getType(byteBuffer));
          }
        });
    // Change the last minor brand from 'MA1B' to 'avis'. Now, the expected output is ANIMATED_AVIF.
    data[24] = 0x61;
    data[25] = 0x76;
    data[26] = 0x69;
    data[27] = 0x73;
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseAvifAndAvisBrandsAsAnimatedAvif() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x1C,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // avis (major brand).
          0x61,
          0x76,
          0x69,
          0x73,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // other minor brands (miaf, avif, MA1B).
          0x6d,
          0x69,
          0x61,
          0x66,
          0x61,
          0x76,
          0x69,
          0x66,
          0x4d,
          0x41,
          0x31,
          0x42
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(byteBuffer));
          }
        });
    // Change the major brand from 'avis' to 'avif'.
    data[11] = 0x66;
    // Change the minor brand from 'avif' to 'avis'.
    data[23] = 0x73;
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.ANIMATED_AVIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void cannotParseAvifMoreThanFiveMinorBrands() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x28,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // mif1 (major brand).
          0x6d,
          0x69,
          0x66,
          0x31,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // more than five minor brands with the sixth one being avif (mif1, miaf, MA1B, mif1,
          // miab, avif).
          0x6d,
          0x69,
          0x66,
          0x31,
          0x6d,
          0x69,
          0x61,
          0x66,
          0x4d,
          0x41,
          0x31,
          0x42,
          0x6d,
          0x69,
          0x66,
          0x31,
          0x6d,
          0x69,
          0x61,
          0x66,
          0x61,
          0x76,
          0x69,
          0x66,
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertNotEquals(ImageType.AVIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertNotEquals(ImageType.AVIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseRealAnimatedAvifFile() throws IOException {
    byte[] data =
        ByteStreams.toByteArray(TestResourceUtil.openResource(getClass(), "animated_avif.avif"));
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertThat(parser.getType(is)).isEqualTo(ImageType.ANIMATED_AVIF);
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertThat(parser.getType(byteBuffer)).isEqualTo(ImageType.ANIMATED_AVIF);
          }
        });
  }

  @Test
  public void canParseHeifMajorBrand() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x1C,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // heic (major brand).
          0x68,
          0x65,
          0x69,
          0x63,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // other minor brands (mif1, msf1, hevc).
          0x6d,
          0x69,
          0x66,
          0x31,
          0x6d,
          0x73,
          0x66,
          0x31,
          0x68,
          0x65,
          0x76,
          0x63
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.HEIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.HEIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void canParseHeifMinorBrand() throws IOException {
    byte[] data =
        new byte[] {
          // Box Size.
          0x00,
          0x00,
          0x00,
          0x1C,
          // ftyp.
          0x66,
          0x74,
          0x79,
          0x70,
          // mif1 (major brand).
          0x6d,
          0x69,
          0x66,
          0x31,
          // minor version.
          0x00,
          0x00,
          0x00,
          0x00,
          // other minor brands (msf1, heic, hevc).
          0x6d,
          0x73,
          0x66,
          0x31,
          0x68,
          0x65,
          0x69,
          0x63,
          0x68,
          0x65,
          0x76,
          0x63
        };
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.HEIF, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.HEIF, parser.getType(byteBuffer));
          }
        });
  }

  @Test
  public void returnsUnknownTypeForUnknownImageHeaders() throws IOException {
    byte[] data = new byte[] {0x0, 0x0, 0x0, 0x0, 0x0, 0x0, 0x0, 0x0};
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.UNKNOWN, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.UNKNOWN, parser.getType(byteBuffer));
          }
        });
  }

  // Test for #286.
  @Test
  public void handlesParsingOrientationWithMinimalExifSegment() throws IOException {
    byte[] data =
        ByteStreams.toByteArray(TestResourceUtil.openResource(getClass(), "short_exif_sample.jpg"));
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(-1, parser.getOrientation(is, byteArrayPool));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(-1, parser.getOrientation(byteBuffer, byteArrayPool));
          }
        });
  }

  @Test
  public void returnsUnknownForEmptyData() throws IOException {
    runTest(
        new byte[0],
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.UNKNOWN, parser.getType(is));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(ImageType.UNKNOWN, parser.getType(byteBuffer));
          }
        });
  }

  // Test for #387.
  @Test
  public void handlesPartialReads() throws IOException {
    InputStream is = TestResourceUtil.openResource(getClass(), "issue387_rotated_jpeg.jpg");
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertThat(parser.getOrientation(new PartialReadInputStream(is), byteArrayPool)).isEqualTo(6);
  }

  // Test for #387.
  @Test
  public void handlesPartialSkips() throws IOException {
    InputStream is = TestResourceUtil.openResource(getClass(), "issue387_rotated_jpeg.jpg");
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertThat(parser.getOrientation(new PartialSkipInputStream(is), byteArrayPool)).isEqualTo(6);
  }

  @Test
  public void handlesSometimesZeroSkips() throws IOException {
    InputStream is =
        new ByteArrayInputStream(
            new byte[] {(byte) 0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a});
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertEquals(ImageType.PNG, parser.getType(new SometimesZeroSkipInputStream(is)));
  }

  @Test
  public void getOrientation_withExifSegmentLessThanLength_returnsUnknown() throws IOException {
    ByteBuffer jpegHeaderBytes = getExifMagicNumber();
    byte[] data =
        new byte[] {
          jpegHeaderBytes.get(0),
          jpegHeaderBytes.get(1),
          (byte) DefaultImageHeaderParser.SEGMENT_START_ID,
          (byte) DefaultImageHeaderParser.EXIF_SEGMENT_TYPE,
          // SEGMENT_LENGTH
          (byte) 0xFF,
          (byte) 0xFF,
        };
    ByteBuffer byteBuffer = ByteBuffer.wrap(data);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertEquals(
        ImageHeaderParser.UNKNOWN_ORIENTATION, parser.getOrientation(byteBuffer, byteArrayPool));
  }

  @Test
  public void getOrientation_withNonExifSegmentLessThanLength_returnsUnknown() throws IOException {
    ByteBuffer jpegHeaderBytes = getExifMagicNumber();
    byte[] data =
        new byte[] {
          jpegHeaderBytes.get(0),
          jpegHeaderBytes.get(1),
          (byte) DefaultImageHeaderParser.SEGMENT_START_ID,
          // SEGMENT_TYPE (NOT EXIF_SEGMENT_TYPE)
          (byte) 0xE5,
          // SEGMENT_LENGTH
          (byte) 0xFF,
          (byte) 0xFF,
        };
    ByteBuffer byteBuffer = ByteBuffer.wrap(data);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertEquals(
        ImageHeaderParser.UNKNOWN_ORIENTATION, parser.getOrientation(byteBuffer, byteArrayPool));
  }

  @Test
  public void getOrientation_withExifSegmentAndPreambleButLessThanLength_returnsUnknown()
      throws IOException {
    ByteBuffer jpegHeaderBytes = getExifMagicNumber();
    ByteBuffer exifSegmentPreamble =
        ByteBuffer.wrap(DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES);

    ByteBuffer data = ByteBuffer.allocate(2 + 1 + 1 + 2 + exifSegmentPreamble.capacity());
    data.put(jpegHeaderBytes)
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
        // SEGMENT_LENGTH, add two because length includes the segment length short, and one to go
        // beyond the preamble bytes length for the test.
        .putShort(
            (short) (DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES.length + 2 + 1))
        .put(DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES);

    data.position(0);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertEquals(ImageHeaderParser.UNKNOWN_ORIENTATION, parser.getOrientation(data, byteArrayPool));
  }

  @Test
  public void getOrientation_withExifSegmentAndPreambleBetweenLengthAndExpected_returnsUnknown()
      throws IOException {
    ByteBuffer jpegHeaderBytes = getExifMagicNumber();
    ByteBuffer exifSegmentPreamble =
        ByteBuffer.wrap(DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES);

    ByteBuffer data = ByteBuffer.allocate(2 + 1 + 1 + 2 + exifSegmentPreamble.capacity() + 2 + 1);
    data.put(jpegHeaderBytes)
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
        // SEGMENT_LENGTH, add two because length includes the segment length short, and one to go
        // beyond the preamble bytes length for the test.
        .putShort(
            (short) (DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES.length + 2 + 1))
        .put(DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES);

    data.position(0);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    assertEquals(ImageHeaderParser.UNKNOWN_ORIENTATION, parser.getOrientation(data, byteArrayPool));
  }

  @Test
  public void hasJpegMpf_withGainmapFile_returnsTrue() throws IOException {
    byte[] data =
        ByteStreams.toByteArray(
            TestResourceUtil.openResource(getClass(), "small_gainmap_image.jpg"));
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(true, parser.hasJpegMpf(is, byteArrayPool));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(true, parser.hasJpegMpf(byteBuffer, byteArrayPool));
          }
        });
  }

  @Test
  public void hasJpegMpf_withNonGainmapFile_returnsFalse() throws IOException {
    byte[] data =
        ByteStreams.toByteArray(TestResourceUtil.openResource(getClass(), "short_exif_sample.jpg"));
    runTest(
        data,
        new ParserTestCase() {
          @Override
          public void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(false, parser.hasJpegMpf(is, byteArrayPool));
          }

          @Override
          public void run(
              DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
              throws IOException {
            assertEquals(false, parser.hasJpegMpf(byteBuffer, byteArrayPool));
          }
        });
  }

  @Test
  public void getType_doesNotEagerlyBufferOrDiscardTrailingBytes() throws IOException {
    byte[] tail = buildTrailingPayload(16 * 1024);
    assertGetTypeReadsExactHeaderAndPreservesTail(
        new byte[] {(byte) 0xFF, (byte) 0xD8}, ImageType.JPEG, tail);
    assertGetTypeReadsExactHeaderAndPreservesTail(
        new byte[] {'G', 'I', 'F'}, ImageType.GIF, tail);
    assertGetTypeReadsExactHeaderAndPreservesTail(
        generatePngHeaderWithIhdr(6), ImageType.PNG_A, tail);
  }

  @Test
  public void getType_withSmallMarkLimitOnBufferedInputStream_preservesMark() throws IOException {
    byte[] header = new byte[] {(byte) 0xFF, (byte) 0xD8};
    byte[] data = concat(header, buildTrailingPayload(16 * 1024));
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();

    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    BufferedInputStream bis = new BufferedInputStream(counting, 32);
    bis.mark(64);
    assertEquals(ImageType.JPEG, parser.getType(bis));
    assertThat(counting.bytesRead).isLessThan(8192);
    bis.reset();
    assertThat(ByteStreams.toByteArray(bis)).isEqualTo(data);

    CountingInputStream recyclableCounting = new CountingInputStream(new ByteArrayInputStream(data));
    RecyclableBufferedInputStream recyclableBis =
        new RecyclableBufferedInputStream(recyclableCounting, byteArrayPool, 32);
    recyclableBis.mark(64);
    assertEquals(ImageType.JPEG, parser.getType(recyclableBis));
    assertThat(recyclableCounting.bytesRead).isLessThan(8192);
    recyclableBis.reset();
    assertThat(ByteStreams.toByteArray(recyclableBis)).isEqualTo(data);
  }

  @Test
  public void getOrientation_doesNotEagerlyBufferOrDiscardTrailingBytesAndPreservesMark()
      throws IOException {
    byte[] header = buildJpegWithExifOrientation(6);
    byte[] tail = buildTrailingPayload(16 * 1024);
    byte[] data = concat(header, tail);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();

    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertEquals(6, parser.getOrientation(counting, byteArrayPool));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.bytesRead).isLessThan(8192);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);

    CountingInputStream bufferedUnderlying = new CountingInputStream(new ByteArrayInputStream(data));
    BufferedInputStream bis = new BufferedInputStream(bufferedUnderlying, 64);
    bis.mark(128);
    assertEquals(6, parser.getOrientation(bis, byteArrayPool));
    assertThat(bufferedUnderlying.bytesRead).isLessThan(8192);
    bis.reset();
    assertThat(ByteStreams.toByteArray(bis)).isEqualTo(data);
  }

  @Test
  public void hasJpegMpf_doesNotEagerlyBufferOrDiscardTrailingBytesAndPreservesMark()
      throws IOException {
    byte[] header = buildJpegWithMpfSegment();
    byte[] tail = buildTrailingPayload(16 * 1024);
    byte[] data = concat(header, tail);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();

    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertEquals(true, parser.hasJpegMpf(counting, byteArrayPool));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.bytesRead).isLessThan(8192);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);

    CountingInputStream bufferedUnderlying = new CountingInputStream(new ByteArrayInputStream(data));
    BufferedInputStream bis = new BufferedInputStream(bufferedUnderlying, 64);
    bis.mark(128);
    assertEquals(true, parser.hasJpegMpf(bis, byteArrayPool));
    assertThat(bufferedUnderlying.bytesRead).isLessThan(8192);
    bis.reset();
    assertThat(ByteStreams.toByteArray(bis)).isEqualTo(data);
  }

  @Test
  public void getType_pngWebpAvif_usesBoundedSkipsAndPreservesSmallMark() throws IOException {
    byte[] tail = buildTrailingPayload(16 * 1024);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();

    byte[] pngHeader = generatePngHeaderWithIhdr(6);
    CountingInputStream pngCounting =
        new CountingInputStream(new ByteArrayInputStream(concat(pngHeader, tail)));
    assertEquals(ImageType.PNG_A, parser.getType(pngCounting));
    assertThat(pngCounting.bytesRead).isEqualTo(pngHeader.length);
    assertThat(pngCounting.skipCalls).isEqualTo(1);
    assertThat(pngCounting.singleByteReadCalls).isEqualTo(5);
    assertThat(ByteStreams.toByteArray(pngCounting)).isEqualTo(tail);

    CountingInputStream pngMarkUnderlying =
        new CountingInputStream(new ByteArrayInputStream(concat(pngHeader, tail)));
    BufferedInputStream pngBis = new BufferedInputStream(pngMarkUnderlying, 32);
    pngBis.mark(64);
    assertEquals(ImageType.PNG_A, parser.getType(pngBis));
    assertThat(pngMarkUnderlying.bytesRead).isLessThan(8192);
    pngBis.reset();
    assertThat(ByteStreams.toByteArray(pngBis)).isEqualTo(concat(pngHeader, tail));

    // Extended WebP with alpha (21-byte header).
    byte[] webpHeader =
        new byte[] {
          0x52, 0x49, 0x46, 0x46, 0x3c, 0x50, 0x00, 0x00, 0x57, 0x45, 0x42, 0x50, 0x56, 0x50,
          0x38, 0x58, 0x30, 0x50, 0x00, 0x00, 0x10
        };
    CountingInputStream webpCounting =
        new CountingInputStream(new ByteArrayInputStream(concat(webpHeader, tail)));
    assertEquals(ImageType.WEBP_A, parser.getType(webpCounting));
    assertThat(webpCounting.bytesRead).isEqualTo(webpHeader.length);
    assertThat(webpCounting.skipCalls).isEqualTo(2);
    assertThat(ByteStreams.toByteArray(webpCounting)).isEqualTo(tail);

    // AVIF ftyp box with major brand "mif1" and minor brand "avif" (28-byte header).
    byte[] avifHeader =
        new byte[] {
          0x00, 0x00, 0x00, 0x1C, 0x66, 0x74, 0x79, 0x70, 0x6d, 0x69, 0x66, 0x31, 0x00, 0x00,
          0x00, 0x00, 0x6d, 0x69, 0x61, 0x66, 0x61, 0x76, 0x69, 0x66, 0x4d, 0x41, 0x31, 0x42
        };
    CountingInputStream avifCounting =
        new CountingInputStream(new ByteArrayInputStream(concat(avifHeader, tail)));
    assertEquals(ImageType.AVIF, parser.getType(avifCounting));
    assertThat(avifCounting.bytesRead).isEqualTo(avifHeader.length);
    assertThat(avifCounting.skipCalls).isEqualTo(1);
    assertThat(ByteStreams.toByteArray(avifCounting)).isEqualTo(tail);
  }

  @Test
  public void getOrientation_withLargeSkippedAppSegments_usesOOfSegmentsSkipAndBulkReadCalls()
      throws IOException {
    byte[] app0 = buildJpegAppSegment(0xE0, 32 * 1024);
    byte[] app13 = buildJpegAppSegment(0xED, 32 * 1024);
    byte[] exifBody = buildJpegWithExifOrientation(6);
    // Strip leading 2-byte SOI from exifBody so we can append it after skipped APP segments.
    byte[] exifSegment = Arrays.copyOfRange(exifBody, 2, exifBody.length);
    byte[] header =
        concat(new byte[] {(byte) 0xFF, (byte) 0xD8}, concat(concat(app0, app13), exifSegment));
    byte[] tail = buildTrailingPayload(16 * 1024);
    byte[] data = concat(header, tail);

    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertEquals(6, parser.getOrientation(counting, byteArrayPool));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.singleByteReadCalls).isAtMost(16);
    assertThat(counting.skipCalls).isEqualTo(2);
    assertThat(counting.bulkReadCalls).isEqualTo(1);
    assertThat(counting.totalIoCalls()).isLessThan(24);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);

    // Also verify synchronized calls when reading through RecyclableBufferedInputStream.
    RecyclableBufferedInputStream recyclable =
        new RecyclableBufferedInputStream(new ByteArrayInputStream(data), byteArrayPool);
    recyclable.mark(5 * 1024 * 1024);
    CountingInputStream bufferedWrapperCounting = new CountingInputStream(recyclable);
    assertEquals(6, parser.getOrientation(bufferedWrapperCounting, byteArrayPool));
    assertThat(bufferedWrapperCounting.bytesRead).isEqualTo(header.length);
    assertThat(bufferedWrapperCounting.totalIoCalls()).isLessThan(24);
    recyclable.reset();
    assertThat(ByteStreams.toByteArray(recyclable)).isEqualTo(data);
  }

  @Test
  public void getOrientation_withLargeExifSegment_usesBulkReadsAndPreservesTail()
      throws IOException {
    // Max JPEG segment contents length is 65533 (65535 - 2).
    byte[] header = buildJpegWithLargeExifOrientation(8, 65533);
    byte[] tail = buildTrailingPayload(16 * 1024);
    byte[] data = concat(header, tail);

    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertEquals(8, parser.getOrientation(counting, byteArrayPool));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.singleByteReadCalls).isAtMost(8);
    assertThat(counting.bulkReadCalls).isEqualTo(1);
    assertThat(counting.totalIoCalls()).isLessThan(16);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);
  }

  @Test
  public void hasJpegMpf_withLargeIccAndMpfSegments_usesBulkReadsAndPreservesTail()
      throws IOException {
    byte[] iccApp2 = buildJpegApp2SegmentWithPayload(new byte[] {'I', 'C', 'C'}, 65000);
    byte[] mpfApp2 = buildJpegApp2SegmentWithPayload(
        DefaultImageHeaderParser.JPEG_MPF_SEGMENT_PREAMBLE_BYTES, 1024);
    byte[] header = concat(new byte[] {(byte) 0xFF, (byte) 0xD8}, concat(iccApp2, mpfApp2));
    byte[] tail = buildTrailingPayload(16 * 1024);
    byte[] data = concat(header, tail);

    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertThat(parser.hasJpegMpf(counting, byteArrayPool)).isTrue();
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.singleByteReadCalls).isAtMost(12);
    assertThat(counting.bulkReadCalls).isEqualTo(2);
    assertThat(counting.totalIoCalls()).isLessThan(20);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);
  }

  @Test
  public void getOrientation_whenSkipAlwaysReturnsZero_usesBoundedBulkScratchFallback()
      throws IOException {
    byte[] app0 = buildJpegAppSegment(0xE0, 65533);
    byte[] exifBody = buildJpegWithExifOrientation(3);
    byte[] exifSegment = Arrays.copyOfRange(exifBody, 2, exifBody.length);
    byte[] header = concat(new byte[] {(byte) 0xFF, (byte) 0xD8}, concat(app0, exifSegment));
    byte[] tail = buildTrailingPayload(8 * 1024);
    byte[] data = concat(header, tail);

    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    CountingInputStream counting =
        new CountingInputStream(new AlwaysZeroSkipInputStream(new ByteArrayInputStream(data)));
    assertEquals(3, parser.getOrientation(counting, byteArrayPool));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(counting.singleByteReadCalls).isAtMost(12);
    assertThat(counting.bulkReadCalls).isAtMost(20);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);
  }

  private static void assertGetTypeReadsExactHeaderAndPreservesTail(
      byte[] header, ImageType expectedType, byte[] tail) throws IOException {
    byte[] data = concat(header, tail);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    CountingInputStream counting = new CountingInputStream(new ByteArrayInputStream(data));
    assertEquals(expectedType, parser.getType(counting));
    assertThat(counting.bytesRead).isEqualTo(header.length);
    assertThat(ByteStreams.toByteArray(counting)).isEqualTo(tail);
  }

  private static byte[] buildTrailingPayload(int length) {
    byte[] tail = new byte[length];
    for (int i = 0; i < length; i++) {
      tail[i] = (byte) ((i % 251) + 1);
    }
    return tail;
  }

  private static byte[] concat(byte[] first, byte[] second) {
    byte[] combined = Arrays.copyOf(first, first.length + second.length);
    System.arraycopy(second, 0, combined, first.length, second.length);
    return combined;
  }

  private static byte[] buildJpegWithExifOrientation(int orientation) {
    byte[] preamble = DefaultImageHeaderParser.JPEG_EXIF_SEGMENT_PREAMBLE_BYTES;
    int tiffLength = 22;
    int segmentLength = 2 + preamble.length + tiffLength;
    ByteBuffer buffer = ByteBuffer.allocate(2 + 2 + segmentLength);
    buffer
        .putShort((short) DefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
        .putShort((short) segmentLength)
        .put(preamble)
        // Big-endian TIFF ("MM"), magic 0x002A, IFD0 offset 8
        .put((byte) 'M')
        .put((byte) 'M')
        .putShort((short) 0x002A)
        .putInt(8)
        // 1 IFD entry: tag 0x0112 (Orientation), SHORT (3), count 1, value = orientation
        .putShort((short) 1)
        .putShort((short) 0x0112)
        .putShort((short) 3)
        .putInt(1)
        .putShort((short) orientation)
        .putShort((short) 0);
    return buffer.array();
  }

  private static byte[] buildJpegWithMpfSegment() {
    byte[] preamble = DefaultImageHeaderParser.JPEG_MPF_SEGMENT_PREAMBLE_BYTES;
    int segmentLength = 2 + preamble.length + 1;
    ByteBuffer buffer = ByteBuffer.allocate(2 + 2 + segmentLength);
    buffer
        .putShort((short) DefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.APP2_SEGMENT_TYPE)
        .putShort((short) segmentLength)
        .put(preamble)
        .put((byte) 0);
    return buffer.array();
  }

  private static byte[] buildJpegAppSegment(int markerType, int contentsLength) {
    if (contentsLength < 0 || contentsLength > 65533) {
      throw new IllegalArgumentException("Invalid JPEG segment length: " + contentsLength);
    }
    int segmentLength = 2 + contentsLength;
    ByteBuffer buffer = ByteBuffer.allocate(2 + segmentLength);
    buffer
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) markerType)
        .putShort((short) segmentLength);
    return buffer.array();
  }

  private static byte[] buildJpegWithLargeExifOrientation(int orientation, int contentsLength) {
    if (contentsLength < 0 || contentsLength > 65533) {
      throw new IllegalArgumentException("Invalid JPEG segment length: " + contentsLength);
    }
    byte[] exifBase = buildJpegWithExifOrientation(orientation);
    int segmentLength = 2 + contentsLength;
    ByteBuffer buffer = ByteBuffer.allocate(2 + 2 + segmentLength);
    buffer
        .putShort((short) DefaultImageHeaderParser.EXIF_MAGIC_NUMBER)
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.EXIF_SEGMENT_TYPE)
        .putShort((short) segmentLength)
        .put(exifBase, 6, exifBase.length - 6);
    return buffer.array();
  }

  private static byte[] buildJpegApp2SegmentWithPayload(byte[] prefix, int contentsLength) {
    if (contentsLength < 0 || contentsLength > 65533) {
      throw new IllegalArgumentException("Invalid JPEG segment length: " + contentsLength);
    }
    int segmentLength = 2 + contentsLength;
    ByteBuffer buffer = ByteBuffer.allocate(2 + segmentLength);
    buffer
        .put((byte) DefaultImageHeaderParser.SEGMENT_START_ID)
        .put((byte) DefaultImageHeaderParser.APP2_SEGMENT_TYPE)
        .putShort((short) segmentLength)
        .put(prefix);
    return buffer.array();
  }

  private static ByteBuffer getExifMagicNumber() {
    ByteBuffer jpegHeaderBytes = ByteBuffer.allocate(2);
    jpegHeaderBytes.putShort((short) DefaultImageHeaderParser.EXIF_MAGIC_NUMBER);
    jpegHeaderBytes.position(0);
    return jpegHeaderBytes;
  }

  private interface ParserTestCase {
    void run(DefaultImageHeaderParser parser, InputStream is, ArrayPool byteArrayPool)
        throws IOException;

    void run(DefaultImageHeaderParser parser, ByteBuffer byteBuffer, ArrayPool byteArrayPool)
        throws IOException;
  }

  private static void runTest(byte[] data, ParserTestCase test) throws IOException {
    InputStream is = new ByteArrayInputStream(data);
    DefaultImageHeaderParser parser = new DefaultImageHeaderParser();
    test.run(parser, is, new LruArrayPool());

    ByteBuffer buffer = ByteBuffer.wrap(data);
    parser = new DefaultImageHeaderParser();
    test.run(parser, buffer, new LruArrayPool());
  }

  private static byte[] generatePngHeaderWithIhdr(int bitDepth) {
    byte[] result = new byte[PNG_HEADER_WITH_IHDR_CHUNK.length];
    System.arraycopy(PNG_HEADER_WITH_IHDR_CHUNK, 0, result, 0, PNG_HEADER_WITH_IHDR_CHUNK.length);
    result[result.length - 1] = (byte) bitDepth;
    return result;
  }

  private static class SometimesZeroSkipInputStream extends FilterInputStream {
    boolean returnZeroFlag = true;

    SometimesZeroSkipInputStream(InputStream in) {
      super(in);
    }

    @Override
    public long skip(long byteCount) throws IOException {
      final long result;
      if (returnZeroFlag) {
        result = 0;
      } else {
        result = super.skip(byteCount);
      }
      returnZeroFlag = !returnZeroFlag;
      return result;
    }
  }

  private static class PartialSkipInputStream extends FilterInputStream {

    PartialSkipInputStream(InputStream in) {
      super(in);
    }

    @Override
    public long skip(long byteCount) throws IOException {
      long toActuallySkip = byteCount / 2;
      if (byteCount == 1) {
        toActuallySkip = 1;
      }
      return super.skip(toActuallySkip);
    }
  }

  private static class PartialReadInputStream extends FilterInputStream {

    PartialReadInputStream(InputStream in) {
      super(in);
    }

    @Override
    public int read(@NonNull byte[] buffer, int byteOffset, int byteCount) throws IOException {
      int toActuallyRead = byteCount / 2;
      if (byteCount == 1) {
        toActuallyRead = 1;
      }
      return super.read(buffer, byteOffset, toActuallyRead);
    }
  }

  private static class AlwaysZeroSkipInputStream extends FilterInputStream {
    AlwaysZeroSkipInputStream(InputStream in) {
      super(in);
    }

    @Override
    public long skip(long byteCount) {
      return 0L;
    }
  }

  private static class CountingInputStream extends FilterInputStream {
    int bytesRead;
    int singleByteReadCalls;
    int bulkReadCalls;
    int skipCalls;

    CountingInputStream(InputStream in) {
      super(in);
    }

    int totalIoCalls() {
      return singleByteReadCalls + bulkReadCalls + skipCalls;
    }

    @Override
    public int read() throws IOException {
      singleByteReadCalls++;
      int result = super.read();
      if (result != -1) {
        bytesRead++;
      }
      return result;
    }

    @Override
    public int read(@NonNull byte[] buffer, int byteOffset, int byteCount) throws IOException {
      bulkReadCalls++;
      int read = super.read(buffer, byteOffset, byteCount);
      if (read > 0) {
        bytesRead += read;
      }
      return read;
    }

    @Override
    public long skip(long byteCount) throws IOException {
      skipCalls++;
      long skipped = super.skip(byteCount);
      if (skipped > 0) {
        bytesRead += (int) skipped;
      }
      return skipped;
    }
  }
}
