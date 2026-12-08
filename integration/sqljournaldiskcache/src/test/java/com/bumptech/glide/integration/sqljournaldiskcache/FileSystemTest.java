package com.bumptech.glide.integration.sqljournaldiskcache;

import static com.google.common.truth.Truth.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.io.File;
import java.io.IOException;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;
import org.junit.runner.RunWith;
import org.junit.runners.JUnit4;

@RunWith(JUnit4.class)
public final class FileSystemTest {
  @Rule public final TemporaryFolder temporaryFolder = new TemporaryFolder();

  private final FileSystem fileSystem = new FileSystem() {};

  @Test
  public void getDirectorySize_whenListFilesReturnsNull_returnsZeroWithoutThrowing() {
    File directory = mock(File.class);
    when(directory.isDirectory()).thenReturn(true);
    when(directory.listFiles()).thenReturn(null);

    assertThat(fileSystem.getDirectorySize(directory)).isEqualTo(0L);
  }

  @Test
  public void deleteAll_whenListFilesReturnsNull_returnsFalseWithoutThrowing() {
    File directory = mock(File.class);
    when(directory.isDirectory()).thenReturn(true);
    when(directory.listFiles()).thenReturn(null);

    assertThat(fileSystem.deleteAll(directory)).isFalse();
  }

  @Test
  public void getDirectorySize_andDeleteAll_withNestedFiles_computesAndDeletesRecursively()
      throws IOException {
    File root = temporaryFolder.newFolder("cache");
    File subDir = new File(root, "nested");
    assertThat(subDir.mkdirs()).isTrue();
    DiskCacheUtils.writeToFile(new File(root, "a"), "hello");
    DiskCacheUtils.writeToFile(new File(subDir, "b"), "world!");

    assertThat(fileSystem.getDirectorySize(root)).isEqualTo(11L);
    assertThat(fileSystem.deleteAll(root)).isTrue();
    assertThat(fileSystem.getDirectorySize(root)).isEqualTo(0L);
  }
}
