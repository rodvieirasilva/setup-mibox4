package app.rjfiles;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class StoragePathsTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    private static final StoragePaths.DirCheck ALWAYS_READABLE =
            d -> d != null && d.isDirectory() && d.canRead();

    private static final StoragePaths.SymlinkCheck NIO_SYMLINK_CHECK = new StoragePaths.SymlinkCheck() {
        @Override
        public boolean isSymlink(File f) {
            return f != null && Files.isSymbolicLink(f.toPath());
        }

        @Override
        public boolean existsNoFollow(File f) {
            return f != null && Files.exists(f.toPath(), LinkOption.NOFOLLOW_LINKS);
        }
    };

    private static final StoragePaths.SameFileCheck NIO_SAME_FILE_CHECK = (a, b) -> {
        try {
            return Files.isSameFile(a.toPath(), b.toPath());
        } catch (IOException e) {
            return false;
        }
    };

    @Test
    public void discoverRoots_multiRootSortingAndPureReadLocal() throws Exception {
        File primary = tmp.newFolder("primary");
        File storage = tmp.newFolder("storage");
        File usbB = new File(storage, "BEEF-0002");
        File usbA = new File(storage, "abcd-0001");
        File ignoredSelf = new File(storage, "self");
        File ignoredEmulated = new File(storage, "emulated");
        File ignoredEnc = new File(storage, "enc_emulated");
        File ignoredHidden = new File(storage, ".hidden");
        assertTrue(usbB.mkdir());
        assertTrue(usbA.mkdir());
        assertTrue(ignoredSelf.mkdir());
        assertTrue(ignoredEmulated.mkdir());
        assertTrue(ignoredEnc.mkdir());
        assertTrue(ignoredHidden.mkdir());

        // Non-existent localFallbackDir must NOT be created by discoverRoots (pure-read).
        File missingLocal = new File(tmp.getRoot(), "does-not-exist-local");
        List<StoragePaths.StorageRoot> rootsWithoutLocal =
                StoragePaths.discoverRoots(primary, storage, missingLocal, ALWAYS_READABLE);
        assertFalse("discoverRoots must not create localFallbackDir", missingLocal.exists());
        assertEquals(3, rootsWithoutLocal.size());
        assertEquals(StoragePaths.PRIMARY_ROOT_ID, rootsWithoutLocal.get(0).id);
        assertEquals("abcd-0001", rootsWithoutLocal.get(1).id);
        assertEquals("BEEF-0002", rootsWithoutLocal.get(2).id);
        assertEquals(primary.getCanonicalPath(), rootsWithoutLocal.get(0).canonicalPath);
        assertTrue(rootsWithoutLocal.get(0).writable);

        // Once localFallbackDir exists, it appears last with external-present title.
        File local = tmp.newFolder("local");
        List<StoragePaths.StorageRoot> rootsWithLocal =
                StoragePaths.discoverRoots(primary, storage, local, ALWAYS_READABLE);
        assertEquals(4, rootsWithLocal.size());
        StoragePaths.StorageRoot localRoot = rootsWithLocal.get(3);
        assertEquals(StoragePaths.LOCAL_ROOT_ID, localRoot.id);
        assertTrue(localRoot.local);
        assertFalse(localRoot.primary);
        assertEquals("Mi Box Internal (RJ Files)", localRoot.title);
        assertEquals(local.getCanonicalPath(), localRoot.canonicalPath);
    }

    @Test
    public void discoverRoots_primaryUnmountedFallsBackToLocal() throws Exception {
        File primary = new File(tmp.getRoot(), "unmounted-primary");
        File storage = tmp.newFolder("empty-storage");
        File local = tmp.newFolder("local");

        List<StoragePaths.StorageRoot> roots =
                StoragePaths.discoverRoots(primary, storage, local, ALWAYS_READABLE);
        assertEquals(1, roots.size());
        assertEquals(StoragePaths.LOCAL_ROOT_ID, roots.get(0).id);
        assertEquals("Mi Box Internal (No USB/SD)", roots.get(0).title);
    }

    @Test
    public void discoverRoots_deduplicatesSymlinkedVolumes() throws Exception {
        File primary = tmp.newFolder("primary");
        File storage = tmp.newFolder("storage");
        File realUsb = new File(storage, "AAAA-1111");
        assertTrue(realUsb.mkdir());
        Files.createSymbolicLink(new File(storage, "BBBB-2222").toPath(), primary.toPath());
        Files.createSymbolicLink(new File(storage, "CCCC-3333").toPath(), realUsb.toPath());
        File local = tmp.newFolder("local");

        List<StoragePaths.StorageRoot> roots =
                StoragePaths.discoverRoots(primary, storage, local, ALWAYS_READABLE);
        assertEquals(3, roots.size());
        assertEquals(StoragePaths.PRIMARY_ROOT_ID, roots.get(0).id);
        assertEquals("AAAA-1111", roots.get(1).id);
        assertEquals(StoragePaths.LOCAL_ROOT_ID, roots.get(2).id);
    }

    @Test
    public void rootsEqual_comparesOrderedIdCanonicalAndWritable() throws Exception {
        File dirA = tmp.newFolder("a");
        File dirB = tmp.newFolder("b");
        StoragePaths.StorageRoot r1 = new StoragePaths.StorageRoot(
                "primary", "Title1", dirA, dirA.getCanonicalPath(), true, false, true);
        StoragePaths.StorageRoot r1Same = new StoragePaths.StorageRoot(
                "primary", "Different Title", dirA, dirA.getCanonicalPath(), true, false, true);
        StoragePaths.StorageRoot r1Ro = new StoragePaths.StorageRoot(
                "primary", "Title1", dirA, dirA.getCanonicalPath(), true, false, false);
        StoragePaths.StorageRoot r2 = new StoragePaths.StorageRoot(
                "USB1", "USB", dirB, dirB.getCanonicalPath(), false, false, true);

        assertTrue(StoragePaths.rootsEqual(Collections.singletonList(r1), Collections.singletonList(r1Same)));
        assertFalse(StoragePaths.rootsEqual(Collections.singletonList(r1), Collections.singletonList(r1Ro)));
        assertFalse(StoragePaths.rootsEqual(Arrays.asList(r1, r2), Arrays.asList(r2, r1)));
        assertFalse(StoragePaths.rootsEqual(Collections.singletonList(r1), Arrays.asList(r1, r2)));
        assertFalse(StoragePaths.rootsEqual(Collections.singletonList(r1), null));
        assertTrue(StoragePaths.rootsEqual(null, null));
    }

    @Test
    public void isValidExternalRootId_rejectsReservedAndUnsafeNames() {
        assertTrue(StoragePaths.isValidExternalRootId("ABCD-1234"));
        assertTrue(StoragePaths.isValidExternalRootId("usb_drive_1"));

        assertFalse(StoragePaths.isValidExternalRootId(null));
        assertFalse(StoragePaths.isValidExternalRootId(""));
        assertFalse(StoragePaths.isValidExternalRootId("self"));
        assertFalse(StoragePaths.isValidExternalRootId("emulated"));
        assertFalse(StoragePaths.isValidExternalRootId("enc_emulated"));
        assertFalse(StoragePaths.isValidExternalRootId("primary"));
        assertFalse(StoragePaths.isValidExternalRootId("local"));
        assertFalse(StoragePaths.isValidExternalRootId("."));
        assertFalse(StoragePaths.isValidExternalRootId(".."));
        assertFalse(StoragePaths.isValidExternalRootId(".hidden"));
        assertFalse(StoragePaths.isValidExternalRootId("a/b"));
        assertFalse(StoragePaths.isValidExternalRootId("a:b"));
        assertFalse(StoragePaths.isValidExternalRootId("a\0b"));
    }

    @Test
    public void isValidDisplayName_validatesFat32ControlCharsAndUtf8Length() {
        assertTrue(StoragePaths.isValidDisplayName("backup.json"));
        assertTrue(StoragePaths.isValidDisplayName("  backup.json  "));
        assertTrue(StoragePaths.isValidDisplayName(".nomedia"));
        assertTrue(StoragePaths.isValidDisplayName("arquivo_portugu\u00EAs.txt"));

        assertFalse(StoragePaths.isValidDisplayName(null));
        assertFalse(StoragePaths.isValidDisplayName(""));
        assertFalse(StoragePaths.isValidDisplayName("   "));
        assertFalse(StoragePaths.isValidDisplayName("."));
        assertFalse(StoragePaths.isValidDisplayName(".."));
        assertFalse(StoragePaths.isValidDisplayName("trailing."));
        assertFalse(StoragePaths.isValidDisplayName("trailing.   "));
        assertFalse(StoragePaths.isValidDisplayName("a/b"));
        assertFalse(StoragePaths.isValidDisplayName("a\\b"));
        assertFalse(StoragePaths.isValidDisplayName("a:b"));
        assertFalse(StoragePaths.isValidDisplayName("a*b"));
        assertFalse(StoragePaths.isValidDisplayName("a?b"));
        assertFalse(StoragePaths.isValidDisplayName("a\"b"));
        assertFalse(StoragePaths.isValidDisplayName("a<b"));
        assertFalse(StoragePaths.isValidDisplayName("a>b"));
        assertFalse(StoragePaths.isValidDisplayName("a|b"));
        assertFalse(StoragePaths.isValidDisplayName("a\0b"));
        assertFalse(StoragePaths.isValidDisplayName("a\nb"));
        assertFalse(StoragePaths.isValidDisplayName("a\tb"));
        assertFalse(StoragePaths.isValidDisplayName("a\u001Fb"));
        assertFalse(StoragePaths.isValidDisplayName("a\u007Fb"));
        assertFalse(StoragePaths.isValidDisplayName("foo\n"));

        // Exact 255 UTF-8 bytes allowed; 256 rejected.
        StringBuilder exact255 = new StringBuilder();
        for (int i = 0; i < 255; i++) exact255.append('a');
        assertTrue(StoragePaths.isValidDisplayName(exact255.toString()));
        assertFalse(StoragePaths.isValidDisplayName(exact255.toString() + "a"));

        // Multi-byte UTF-8: 86 * 3 = 258 bytes > 255 -> rejected; 85 * 3 = 255 -> accepted.
        StringBuilder cjk85 = new StringBuilder();
        for (int i = 0; i < 85; i++) cjk85.append('\u4E2D');
        assertTrue(StoragePaths.isValidDisplayName(cjk85.toString()));
        assertFalse(StoragePaths.isValidDisplayName(cjk85.toString() + "\u4E2D"));
    }

    @Test
    public void sanitizeDisplayName_cleansTruncatesAndFallsBack() {
        assertEquals("fallback", StoragePaths.sanitizeDisplayName(null, "fallback"));
        assertEquals("fallback", StoragePaths.sanitizeDisplayName("   ", "fallback"));
        assertEquals("fallback", StoragePaths.sanitizeDisplayName("...", "fallback"));
        assertEquals("fallback", StoragePaths.sanitizeDisplayName(".. ", "fallback"));
        assertEquals("a_b_c_d_e_f_g_h_i", StoragePaths.sanitizeDisplayName("a/b\\c:d*e?f\"g<h>i", "fallback"));
        assertEquals("hello_world", StoragePaths.sanitizeDisplayName("  hello\0world...  ", "fallback"));
        assertEquals("line1_line2", StoragePaths.sanitizeDisplayName("line1\nline2", "fallback"));

        // 199 'a' + ".txt" -> truncated to 200 bytes would end with '.', which must be stripped.
        StringBuilder dotAtBoundary = new StringBuilder();
        for (int i = 0; i < 199; i++) dotAtBoundary.append('a');
        dotAtBoundary.append(".txt");
        String sanitizedDot = StoragePaths.sanitizeDisplayName(dotAtBoundary.toString(), "fallback");
        assertEquals(199, sanitizedDot.length());
        assertFalse(sanitizedDot.endsWith("."));
        assertTrue(StoragePaths.isValidDisplayName(sanitizedDot));

        // 70 3-byte CJK chars (210 bytes) -> capped cleanly at 66 chars (198 bytes).
        StringBuilder cjk = new StringBuilder();
        for (int i = 0; i < 70; i++) cjk.append('\u4E2D');
        String sanitizedCjk = StoragePaths.sanitizeDisplayName(cjk.toString(), "fallback");
        assertEquals(66, sanitizedCjk.length());
        assertTrue(sanitizedCjk.getBytes(StandardCharsets.UTF_8).length <= 200);
        assertTrue(StoragePaths.isValidDisplayName(sanitizedCjk));

        // 60 4-byte emoji (240 bytes, surrogate pairs) -> capped cleanly at 50 emoji (200 bytes).
        StringBuilder emoji = new StringBuilder();
        for (int i = 0; i < 60; i++) emoji.append("\uD83D\uDE00");
        String sanitizedEmoji = StoragePaths.sanitizeDisplayName(emoji.toString(), "fallback");
        assertEquals(100, sanitizedEmoji.length()); // 50 surrogate pairs
        assertEquals(200, sanitizedEmoji.getBytes(StandardCharsets.UTF_8).length);
        assertTrue(StoragePaths.isValidDisplayName(sanitizedEmoji));
    }

    @Test
    public void docIdAndResolveFile_roundtripsAndRejectsInvalidPaths() throws Exception {
        File primary = tmp.newFolder("primary");
        File storage = tmp.newFolder("storage");
        File usb = new File(storage, "USB-42");
        assertTrue(usb.mkdir());
        File local = tmp.newFolder("local");
        File outside = tmp.newFolder("outside");

        List<StoragePaths.StorageRoot> roots =
                StoragePaths.discoverRoots(primary, storage, local, ALWAYS_READABLE);

        File primaryFile = new File(primary, "Movies/film.mkv");
        assertTrue(primaryFile.getParentFile().mkdirs());
        assertTrue(primaryFile.createNewFile());
        String pId = StoragePaths.docIdFor(primaryFile, roots, primary, storage, local);
        assertEquals("primary:Movies/film.mkv", pId);
        assertEquals(
                primaryFile.getCanonicalFile(),
                StoragePaths.resolveFile(pId, roots, primary, storage, local, ALWAYS_READABLE));

        File usbFile = new File(usb, "tiviate.tmb");
        assertTrue(usbFile.createNewFile());
        String uId = StoragePaths.docIdFor(usbFile, roots, primary, storage, local);
        assertEquals("USB-42:tiviate.tmb", uId);
        assertEquals(
                usbFile.getCanonicalFile(),
                StoragePaths.resolveFile(uId, roots, primary, storage, local, ALWAYS_READABLE));

        File localFile = new File(local, "Tiviate/backup.tmb");
        assertTrue(localFile.getParentFile().mkdirs());
        assertTrue(localFile.createNewFile());
        String lId = StoragePaths.docIdFor(localFile, roots, primary, storage, local);
        assertEquals("local:Tiviate/backup.tmb", lId);
        assertEquals(
                localFile.getCanonicalFile(),
                StoragePaths.resolveFile(lId, roots, primary, storage, local, ALWAYS_READABLE));

        // Outside all roots must throw IllegalArgumentException (never fabricate "primary:...").
        File outsideFile = new File(outside, "secret.txt");
        assertTrue(outsideFile.createNewFile());
        try {
            StoragePaths.docIdFor(outsideFile, roots, primary, storage, local);
            fail("Expected IllegalArgumentException for path outside all known storage roots");
        } catch (IllegalArgumentException expected) {
            assertTrue(expected.getMessage().contains("outside"));
        }

        // relativePath outside base must throw IllegalArgumentException.
        try {
            StoragePaths.relativePath(primary.getCanonicalPath(), outsideFile.getCanonicalPath());
            fail("Expected IllegalArgumentException from relativePath");
        } catch (IllegalArgumentException expected) {
            // ok
        }

        // Traversal segments and null/NUL must be rejected.
        for (String bad : new String[]{
                null,
                "primary:a\0b",
                "primary:.",
                "primary:..",
                "primary:Movies/..",
                "primary:Movies/./film.mkv",
                "primary:../outside/secret.txt"
        }) {
            try {
                StoragePaths.resolveFile(bad, roots, primary, storage, local, ALWAYS_READABLE);
                fail("Expected FileNotFoundException for docId: " + bad);
            } catch (FileNotFoundException expected) {
                // ok
            }
        }

        // Symlink inside root pointing outside root must be rejected.
        File escapeLink = new File(primary, "escape");
        Files.createSymbolicLink(escapeLink.toPath(), outsideFile.toPath());
        try {
            StoragePaths.resolveFile("primary:escape", roots, primary, storage, local, ALWAYS_READABLE);
            fail("Expected FileNotFoundException for escaping symlink");
        } catch (FileNotFoundException expected) {
            // ok
        }

        // Symlink inside root pointing to another file inside the SAME root resolves to canonical File.
        File internalLink = new File(primary, "alias.mkv");
        Files.createSymbolicLink(internalLink.toPath(), primaryFile.toPath());
        File resolvedAlias = StoragePaths.resolveFile(
                "primary:alias.mkv", roots, primary, storage, local, ALWAYS_READABLE);
        assertEquals(primaryFile.getCanonicalPath(), resolvedAlias.getPath());

        // Fallback primary/external roots rejected when DirCheck says unmounted.
        StoragePaths.DirCheck neverUsable = d -> false;
        try {
            StoragePaths.resolveFile(
                    "primary:Movies/film.mkv", Collections.emptyList(), primary, storage, local, neverUsable);
            fail("Expected FileNotFoundException when fallback primary fails DirCheck");
        } catch (FileNotFoundException expected) {
            // ok
        }
        try {
            StoragePaths.resolveFile(
                    "USB-42:tiviate.tmb", Collections.emptyList(), primary, storage, local, neverUsable);
            fail("Expected FileNotFoundException when fallback external root fails DirCheck");
        } catch (FileNotFoundException expected) {
            // ok
        }

        // resolveFile must NOT mkdirs() missing localFallbackDir.
        File missingLocal = new File(tmp.getRoot(), "missing-local-resolve");
        try {
            StoragePaths.resolveFile(
                    "local:", Collections.emptyList(), primary, storage, missingLocal, ALWAYS_READABLE);
            fail("Expected FileNotFoundException for missing localFallbackDir");
        } catch (FileNotFoundException expected) {
            assertFalse(missingLocal.exists());
        }
    }

    @Test
    public void snapshotAndSort_handlesNullEmptyAndSorting() throws Exception {
        assertNull(StoragePaths.snapshotAndSort(null));
        assertNull(StoragePaths.snapshotAndSort(new File(tmp.getRoot(), "nope")));
        File regFile = tmp.newFile("single.txt");
        assertNull(StoragePaths.snapshotAndSort(regFile));

        File emptyDir = tmp.newFolder("empty");
        List<StoragePaths.DirEntry> emptyEntries = StoragePaths.snapshotAndSort(emptyDir);
        assertNotNull(emptyEntries);
        assertTrue(emptyEntries.isEmpty());

        File dir = tmp.newFolder("sorted");
        assertTrue(new File(dir, "zeta").mkdir());
        assertTrue(new File(dir, "Alpha").mkdir());
        assertTrue(new File(dir, "alpha").mkdir());
        File fB = new File(dir, "b.txt");
        File fA = new File(dir, "A.txt");
        File fa = new File(dir, "a.txt");
        assertTrue(fB.createNewFile());
        assertTrue(fA.createNewFile());
        assertTrue(fa.createNewFile());
        Files.write(fA.toPath(), "hello".getBytes(StandardCharsets.UTF_8));

        List<StoragePaths.DirEntry> entries = StoragePaths.snapshotAndSort(dir);
        assertNotNull(entries);
        assertEquals(6, entries.size());
        assertEquals("Alpha", entries.get(0).name);
        assertTrue(entries.get(0).directory);
        assertEquals("alpha", entries.get(1).name);
        assertTrue(entries.get(1).directory);
        assertEquals("zeta", entries.get(2).name);
        assertTrue(entries.get(2).directory);
        assertEquals("A.txt", entries.get(3).name);
        assertFalse(entries.get(3).directory);
        assertEquals(5L, entries.get(3).length);
        assertTrue(entries.get(3).lastModified > 0L);
        assertEquals("a.txt", entries.get(4).name);
        assertEquals("b.txt", entries.get(5).name);

        // Unreadable directory returns null (distinct from empty) on non-root Linux.
        File unreadable = tmp.newFolder("unreadable");
        if (unreadable.setReadable(false)) {
            try {
                if (unreadable.listFiles() == null) {
                    assertNull(StoragePaths.snapshotAndSort(unreadable));
                }
            } finally {
                unreadable.setReadable(true);
            }
        }
    }

    @Test
    public void deleteRecursive_handlesSymlinkToExternalDirLoopAndDanglingSymlink() throws Exception {
        // 1. Symlink to external directory must NOT recurse into or delete external directory.
        File externalDir = tmp.newFolder("external-precious");
        File preciousFile = new File(externalDir, "keep-me.txt");
        Files.write(preciousFile.toPath(), "important".getBytes(StandardCharsets.UTF_8));

        File victimDir = tmp.newFolder("victim");
        File normalChild = new File(victimDir, "trash.txt");
        assertTrue(normalChild.createNewFile());
        Path linkToExternal = new File(victimDir, "ext-link").toPath();
        Files.createSymbolicLink(linkToExternal, externalDir.toPath());

        assertTrue(StoragePaths.deleteRecursive(victimDir, NIO_SYMLINK_CHECK));
        assertFalse(victimDir.exists());
        assertTrue("External dir must survive!", externalDir.exists());
        assertTrue("External file must survive!", preciousFile.exists());

        // 2. Symlink loop must NOT cause StackOverflowError.
        File loopDir = tmp.newFolder("loop-dir");
        File subDir = new File(loopDir, "sub");
        assertTrue(subDir.mkdir());
        Files.createSymbolicLink(new File(subDir, "self-loop").toPath(), loopDir.toPath());

        assertTrue(StoragePaths.deleteRecursive(loopDir, NIO_SYMLINK_CHECK));
        assertFalse(loopDir.exists());

        // 3. Dangling symlink must be recognized and deleted cleanly.
        File danglingHost = tmp.newFolder("dangling-host");
        File danglingLink = new File(danglingHost, "dangling");
        Files.createSymbolicLink(danglingLink.toPath(), new File(tmp.getRoot(), "nonexistent-target").toPath());
        assertFalse(danglingLink.exists());
        assertTrue(NIO_SYMLINK_CHECK.existsNoFollow(danglingLink));

        assertTrue(StoragePaths.deleteRecursive(danglingLink, NIO_SYMLINK_CHECK));
        assertFalse(NIO_SYMLINK_CHECK.existsNoFollow(danglingLink));

        // 4. Non-existent target returns false.
        assertFalse(StoragePaths.deleteRecursive(new File(tmp.getRoot(), "no-such-file"), NIO_SYMLINK_CHECK));
    }

    @Test
    public void createUniqueEntry_createsAndDisambiguatesFilesAndDirs() throws Exception {
        File parent = tmp.newFolder("create-parent");

        File f0 = StoragePaths.createUniqueEntry(parent, "foo.json", false);
        File f1 = StoragePaths.createUniqueEntry(parent, "foo.json", false);
        File f2 = StoragePaths.createUniqueEntry(parent, "foo.json", false);
        assertEquals("foo.json", f0.getName());
        assertEquals("foo (1).json", f1.getName());
        assertEquals("foo (2).json", f2.getName());
        assertTrue(f0.isFile() && f1.isFile() && f2.isFile());

        File d0 = StoragePaths.createUniqueEntry(parent, "bar", true);
        File d1 = StoragePaths.createUniqueEntry(parent, "bar", true);
        assertEquals("bar", d0.getName());
        assertEquals("bar (1)", d1.getName());
        assertTrue(d0.isDirectory() && d1.isDirectory());

        // File-vs-dir collision disambiguates instead of throwing or clobbering.
        File fileCollidingWithDir = StoragePaths.createUniqueEntry(parent, "bar", false);
        assertEquals("bar (2)", fileCollidingWithDir.getName());
        assertTrue(fileCollidingWithDir.isFile());

        File dirCollidingWithFile = StoragePaths.createUniqueEntry(parent, "foo.json", true);
        assertEquals("foo.json (1)", dirCollidingWithFile.getName());
        assertTrue(dirCollidingWithFile.isDirectory());

        // Long filename near 255 UTF-8 bytes disambiguates within 255-byte limit.
        StringBuilder longBase = new StringBuilder();
        for (int i = 0; i < 250; i++) longBase.append('x');
        String longName = longBase.toString() + ".json";
        File long0 = StoragePaths.createUniqueEntry(parent, longName, false);
        File long1 = StoragePaths.createUniqueEntry(parent, longName, false);
        assertTrue(long0.isFile() && long1.isFile());
        assertTrue(long1.getName().endsWith(" (1).json"));
        assertTrue(long1.getName().getBytes(StandardCharsets.UTF_8).length <= 255);

        // Invalid display name rejected.
        try {
            StoragePaths.createUniqueEntry(parent, "../evil", false);
            fail("Expected FileNotFoundException for invalid displayName");
        } catch (FileNotFoundException expected) {
            // ok
        }
    }

    @Test
    public void safeRename_normalNoOpConflictAndCaseOnlySameInode() throws Exception {
        File parent = tmp.newFolder("rename-parent");
        File src = new File(parent, "alpha.txt");
        Files.write(src.toPath(), "payload".getBytes(StandardCharsets.UTF_8));

        // No-op rename returns null.
        assertNull(StoragePaths.safeRename(src, "alpha.txt", NIO_SAME_FILE_CHECK));
        assertTrue(src.exists());

        // Normal rename succeeds.
        File renamed = StoragePaths.safeRename(src, "beta.txt", NIO_SAME_FILE_CHECK);
        assertNotNull(renamed);
        assertEquals("beta.txt", renamed.getName());
        assertFalse(src.exists());
        assertTrue(renamed.exists());

        // Conflict with a different existing file throws FileNotFoundException.
        File other = new File(parent, "Beta.txt");
        Files.write(other.toPath(), "other".getBytes(StandardCharsets.UTF_8));
        try {
            StoragePaths.safeRename(renamed, "Beta.txt", NIO_SAME_FILE_CHECK);
            fail("Expected FileNotFoundException for distinct existing target");
        } catch (FileNotFoundException expected) {
            assertTrue(expected.getMessage().contains("Target already exists"));
        }
        assertTrue(renamed.exists());
        assertTrue(other.exists());

        // Case-only same-inode rename succeeds via two-step temp sibling.
        // Simulate case-insensitive FS visibility by creating a hard link (same inode) at target case.
        File ciSrc = new File(parent, "notes.txt");
        Files.write(ciSrc.toPath(), "case-only-data".getBytes(StandardCharsets.UTF_8));
        File ciAlias = new File(parent, "Notes.txt");
        Files.createLink(ciAlias.toPath(), ciSrc.toPath());
        assertTrue(NIO_SAME_FILE_CHECK.isSameFile(ciSrc, ciAlias));

        File ciDst = StoragePaths.safeRename(ciSrc, "Notes.txt", NIO_SAME_FILE_CHECK);
        assertNotNull(ciDst);
        assertEquals("Notes.txt", ciDst.getName());
        assertTrue(ciDst.exists());
        assertFalse(ciSrc.exists());
        assertEquals("case-only-data", new String(Files.readAllBytes(ciDst.toPath()), StandardCharsets.UTF_8));
        // Ensure no leftover .rjtmp.* file in parent.
        for (String name : parent.list()) {
            assertFalse("Temp rename file leaked: " + name, name.startsWith(".rjtmp."));
        }
    }

    @Test
    public void isChildDocument_enforcesDirectoryParentAndPrefixBoundary() throws Exception {
        File dir = tmp.newFolder("dir");
        File sibling = tmp.newFolder("dir2");
        File nested = new File(dir, "sub/file.txt");
        assertTrue(nested.getParentFile().mkdirs());
        assertTrue(nested.createNewFile());
        File siblingFile = new File(sibling, "file.txt");
        assertTrue(siblingFile.createNewFile());

        assertTrue(StoragePaths.isChildDocument(dir, dir));
        assertTrue(StoragePaths.isChildDocument(dir, nested));
        assertFalse(StoragePaths.isChildDocument(dir, sibling));
        assertFalse(StoragePaths.isChildDocument(dir, siblingFile));
        assertFalse("Regular file must not be treated as parent document",
                StoragePaths.isChildDocument(nested, nested));
        assertFalse(StoragePaths.isChildDocument(null, nested));
        assertFalse(StoragePaths.isChildDocument(dir, null));
    }
}
