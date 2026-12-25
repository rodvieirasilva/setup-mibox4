package app.rjfiles;

import java.io.File;
import java.io.FileNotFoundException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * Pure-Java storage root discovery, SAF document ID encoding/decoding,
 * canonical-path traversal guards, and file helpers used by {@link FileBroker}
 * and {@link PickActivity}.
 *
 * Root IDs:
 * - "primary": primary external/emulated storage (when mounted & readable)
 * - "<UUID>": portable external volumes under /storage/<UUID> (when mounted & readable)
 * - "local": always-available internal fallback root backed by app filesDir/Storage,
 *   so SAF browsing and persisted URIs keep working even when adopted/portable USB/SD is unplugged.
 */
final class StoragePaths {

    static final String PRIMARY_ROOT_ID = "primary";
    static final String LOCAL_ROOT_ID = "local";

    private static final int MAX_FILENAME_UTF8_BYTES = 255;
    private static final int MAX_SANITIZED_UTF8_BYTES = 200;
    private static final int MAX_DISAMBIGUATION_ATTEMPTS = 512;

    interface DirCheck {
        boolean isUsable(File dir);
    }

    interface SymlinkCheck {
        boolean isSymlink(File f);
        boolean existsNoFollow(File f);
    }

    interface SameFileCheck {
        boolean isSameFile(File a, File b);
    }

    static final class StorageRoot {
        final String id;
        final String title;
        final File dir;
        final String canonicalPath;
        final boolean primary;
        final boolean local;
        final boolean writable;

        StorageRoot(
                String id,
                String title,
                File dir,
                String canonicalPath,
                boolean primary,
                boolean local,
                boolean writable) {
            this.id = id;
            this.title = title;
            this.dir = dir;
            this.canonicalPath = canonicalPath;
            this.primary = primary;
            this.local = local;
            this.writable = writable;
        }
    }

    static final class DirEntry {
        final File file;
        final String name;
        final boolean directory;
        final long length;
        final long lastModified;

        DirEntry(File file, String name, boolean directory, long length, long lastModified) {
            this.file = file;
            this.name = name;
            this.directory = directory;
            this.length = length;
            this.lastModified = lastModified;
        }
    }

    private StoragePaths() {
    }

    static List<DirEntry> snapshotAndSort(File dir) {
        if (dir == null || !dir.isDirectory()) {
            return null;
        }
        File[] raw = dir.listFiles();
        if (raw == null) {
            return null;
        }
        List<DirEntry> entries = new ArrayList<>(raw.length);
        for (File f : raw) {
            boolean isDir = f.isDirectory();
            long len = isDir ? 0L : f.length();
            long mod = f.lastModified();
            entries.add(new DirEntry(f, f.getName(), isDir, len, mod));
        }
        entries.sort((a, b) -> {
            if (a.directory != b.directory) {
                return a.directory ? -1 : 1;
            }
            int ci = a.name.compareToIgnoreCase(b.name);
            if (ci != 0) {
                return ci;
            }
            return a.name.compareTo(b.name);
        });
        return entries;
    }

    static List<StorageRoot> discoverRoots(
            File primaryCandidate,
            File storageParent,
            File localFallbackDir,
            DirCheck check) {
        DirCheck dirCheck = check != null
                ? check
                : (d -> d != null && d.isDirectory() && d.canRead());
        List<StorageRoot> roots = new ArrayList<>();
        Set<String> seenCanonical = new HashSet<>();

        if (primaryCandidate != null && dirCheck.isUsable(primaryCandidate)) {
            String canon = canonicalOrAbsolute(primaryCandidate);
            seenCanonical.add(canon);
            roots.add(new StorageRoot(
                    PRIMARY_ROOT_ID,
                    "Internal Storage",
                    primaryCandidate,
                    canon,
                    true,
                    false,
                    primaryCandidate.canWrite()));
        }

        if (storageParent != null && storageParent.isDirectory()) {
            File[] entries = storageParent.listFiles();
            if (entries != null) {
                Arrays.sort(entries, (a, b) -> {
                    int ci = a.getName().compareToIgnoreCase(b.getName());
                    return ci != 0 ? ci : a.getName().compareTo(b.getName());
                });
                for (File entry : entries) {
                    String name = entry.getName();
                    if (!isValidExternalRootId(name)) {
                        continue;
                    }
                    if (!dirCheck.isUsable(entry)) {
                        continue;
                    }
                    String canon = canonicalOrAbsolute(entry);
                    if (!seenCanonical.add(canon)) {
                        continue;
                    }
                    roots.add(new StorageRoot(
                            name,
                            "USB \u00B7 " + name,
                            entry,
                            canon,
                            false,
                            false,
                            entry.canWrite()));
                }
            }
        }

        boolean hasExternal = !roots.isEmpty();
        if (localFallbackDir != null && localFallbackDir.isDirectory() && localFallbackDir.canRead()) {
            String canon = canonicalOrAbsolute(localFallbackDir);
            if (seenCanonical.add(canon)) {
                String title = hasExternal
                        ? "Mi Box Internal (RJ Files)"
                        : "Mi Box Internal (No USB/SD)";
                roots.add(new StorageRoot(
                        LOCAL_ROOT_ID,
                        title,
                        localFallbackDir,
                        canon,
                        false,
                        true,
                        localFallbackDir.canWrite()));
            }
        }
        return roots;
    }

    static boolean rootsEqual(List<StorageRoot> a, List<StorageRoot> b) {
        if (a == b) return true;
        if (a == null || b == null || a.size() != b.size()) return false;
        for (int i = 0; i < a.size(); i++) {
            StorageRoot ra = a.get(i);
            StorageRoot rb = b.get(i);
            if (!Objects.equals(ra.id, rb.id)
                    || !Objects.equals(ra.canonicalPath, rb.canonicalPath)
                    || ra.writable != rb.writable) {
                return false;
            }
        }
        return true;
    }

    static boolean isValidExternalRootId(String name) {
        if (name == null || name.isEmpty()) return false;
        if ("self".equals(name)
                || "emulated".equals(name)
                || "enc_emulated".equals(name)
                || PRIMARY_ROOT_ID.equals(name)
                || LOCAL_ROOT_ID.equals(name)) {
            return false;
        }
        if (".".equals(name) || "..".equals(name) || name.charAt(0) == '.') {
            return false;
        }
        return name.indexOf('/') < 0
                && name.indexOf(':') < 0
                && name.indexOf('\0') < 0;
    }

    private static boolean isIllegalNameChar(char c) {
        if (c < 0x20 || c == 0x7F) {
            return true;
        }
        switch (c) {
            case '/':
            case '\\':
            case ':':
            case '*':
            case '?':
            case '"':
            case '<':
            case '>':
            case '|':
                return true;
            default:
                return false;
        }
    }

    static boolean isValidDisplayName(String name) {
        if (name == null) return false;
        for (int i = 0; i < name.length(); i++) {
            if (isIllegalNameChar(name.charAt(i))) {
                return false;
            }
        }
        String trimmed = name.trim();
        if (trimmed.isEmpty() || ".".equals(trimmed) || "..".equals(trimmed)) {
            return false;
        }
        if (trimmed.charAt(trimmed.length() - 1) == '.') {
            return false;
        }
        return trimmed.getBytes(StandardCharsets.UTF_8).length <= MAX_FILENAME_UTF8_BYTES;
    }

    static String sanitizeDisplayName(String raw, String fallback) {
        if (raw == null) {
            return fallback;
        }
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) {
            return fallback;
        }
        StringBuilder sb = new StringBuilder(trimmed.length());
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            sb.append(isIllegalNameChar(c) ? '_' : c);
        }
        String cleaned = stripTrailingDotsAndSpaces(sb.toString()).trim();
        cleaned = truncateUtf8(cleaned, MAX_SANITIZED_UTF8_BYTES);
        cleaned = stripTrailingDotsAndSpaces(cleaned).trim();
        if (!isValidDisplayName(cleaned)) {
            return fallback;
        }
        return cleaned;
    }

    private static String stripTrailingDotsAndSpaces(String s) {
        int end = s.length();
        while (end > 0) {
            char c = s.charAt(end - 1);
            if (c == '.' || c == ' ') {
                end--;
            } else {
                break;
            }
        }
        return s.substring(0, end);
    }

    private static String truncateUtf8(String s, int maxBytes) {
        if (maxBytes <= 0 || s.isEmpty()) {
            return "";
        }
        if (s.getBytes(StandardCharsets.UTF_8).length <= maxBytes) {
            return s;
        }
        int bytes = 0;
        int i = 0;
        while (i < s.length()) {
            int cp = s.codePointAt(i);
            int charCount = Character.charCount(cp);
            int cpBytes = s.substring(i, i + charCount).getBytes(StandardCharsets.UTF_8).length;
            if (bytes + cpBytes > maxBytes) {
                break;
            }
            bytes += cpBytes;
            i += charCount;
        }
        return s.substring(0, i);
    }

    static String canonicalOrAbsolute(File f) {
        try {
            return f.getCanonicalPath();
        } catch (IOException e) {
            return f.getAbsolutePath();
        }
    }

    static boolean isSameOrDescendant(String baseCanon, String targetCanon) {
        if (baseCanon == null || targetCanon == null) return false;
        if (targetCanon.equals(baseCanon)) return true;
        String prefix = baseCanon.endsWith(File.separator) ? baseCanon : baseCanon + File.separator;
        return targetCanon.startsWith(prefix);
    }

    static String relativePath(String baseCanon, String targetCanon) {
        if (!isSameOrDescendant(baseCanon, targetCanon)) {
            throw new IllegalArgumentException(
                    "Target path is outside base path: " + targetCanon + " (base: " + baseCanon + ")");
        }
        if (targetCanon.equals(baseCanon)) return "";
        String prefix = baseCanon.endsWith(File.separator) ? baseCanon : baseCanon + File.separator;
        String rel = targetCanon.substring(prefix.length());
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        return rel;
    }

    static String docIdFor(
            File f,
            List<StorageRoot> roots,
            File fallbackPrimary,
            File storageParent,
            File localFallbackDir) {
        if (f == null) {
            throw new IllegalArgumentException("Path is outside all known storage roots");
        }
        String targetCanon = canonicalOrAbsolute(f);
        StorageRoot best = null;

        if (roots != null) {
            for (StorageRoot root : roots) {
                String rCanon = root.canonicalPath;
                if (isSameOrDescendant(rCanon, targetCanon)) {
                    if (best == null || rCanon.length() > best.canonicalPath.length()) {
                        best = root;
                    }
                }
            }
        }
        if (best != null) {
            return best.id + ":" + relativePath(best.canonicalPath, targetCanon);
        }

        if (localFallbackDir != null) {
            String lCanon = canonicalOrAbsolute(localFallbackDir);
            if (isSameOrDescendant(lCanon, targetCanon)) {
                return LOCAL_ROOT_ID + ":" + relativePath(lCanon, targetCanon);
            }
        }

        if (fallbackPrimary != null) {
            String pCanon = canonicalOrAbsolute(fallbackPrimary);
            if (isSameOrDescendant(pCanon, targetCanon)) {
                return PRIMARY_ROOT_ID + ":" + relativePath(pCanon, targetCanon);
            }
        }

        if (storageParent != null) {
            String sCanon = canonicalOrAbsolute(storageParent);
            if (isSameOrDescendant(sCanon, targetCanon) && !targetCanon.equals(sCanon)) {
                String under = relativePath(sCanon, targetCanon);
                int slash = under.indexOf('/');
                String rootId = slash >= 0 ? under.substring(0, slash) : under;
                String rel = slash >= 0 ? under.substring(slash + 1) : "";
                if (isValidExternalRootId(rootId)) {
                    return rootId + ":" + rel;
                }
            }
        }

        throw new IllegalArgumentException("Path is outside all known storage roots");
    }

    static File resolveFile(
            String docId,
            List<StorageRoot> roots,
            File fallbackPrimary,
            File storageParent,
            File localFallbackDir,
            DirCheck check) throws FileNotFoundException {
        if (docId == null || docId.indexOf('\0') >= 0) {
            throw new FileNotFoundException("Invalid document id");
        }
        int colon = docId.indexOf(':');
        String rootId = colon >= 0 ? docId.substring(0, colon) : PRIMARY_ROOT_ID;
        String rel = colon >= 0 ? docId.substring(colon + 1) : docId;

        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (!rel.isEmpty()) {
            int segStart = 0;
            for (int i = 0; i <= rel.length(); i++) {
                if (i == rel.length() || rel.charAt(i) == '/' || rel.charAt(i) == '\\') {
                    String seg = rel.substring(segStart, i);
                    if (".".equals(seg) || "..".equals(seg)) {
                        throw new FileNotFoundException("Traversal segment in document id: " + docId);
                    }
                    segStart = i + 1;
                }
            }
        }

        File rootDir = null;
        if (roots != null) {
            for (StorageRoot r : roots) {
                if (r.id.equals(rootId)) {
                    rootDir = r.dir;
                    break;
                }
            }
        }

        if (rootDir == null) {
            DirCheck dirCheck = check != null
                    ? check
                    : (d -> d != null && d.isDirectory() && d.canRead());
            if (LOCAL_ROOT_ID.equals(rootId)) {
                if (localFallbackDir != null
                        && localFallbackDir.isDirectory()
                        && localFallbackDir.canRead()) {
                    rootDir = localFallbackDir;
                }
            } else if (PRIMARY_ROOT_ID.equals(rootId)) {
                if (fallbackPrimary != null && dirCheck.isUsable(fallbackPrimary)) {
                    rootDir = fallbackPrimary;
                }
            } else if (isValidExternalRootId(rootId) && storageParent != null) {
                File candidate = new File(storageParent, rootId);
                if (dirCheck.isUsable(candidate)) {
                    rootDir = candidate;
                }
            }
        }

        if (rootDir == null) {
            throw new FileNotFoundException("Storage root not available: " + rootId);
        }

        File target = rel.isEmpty() ? rootDir : new File(rootDir, rel);
        try {
            String rootCanon = rootDir.getCanonicalPath();
            String targetCanon = target.getCanonicalPath();
            if (!isSameOrDescendant(rootCanon, targetCanon)) {
                throw new FileNotFoundException("Path escapes root: " + docId);
            }
            return new File(targetCanon);
        } catch (IOException e) {
            throw new FileNotFoundException(docId);
        }
    }

    static StorageRoot findRootForDir(File f, List<StorageRoot> roots) {
        if (f == null || roots == null) {
            return null;
        }
        String canon = canonicalOrAbsolute(f);
        for (StorageRoot r : roots) {
            if (canon.equals(r.canonicalPath)) {
                return r;
            }
        }
        return null;
    }

    static boolean isChildDocument(File parent, File child) {
        if (parent == null || child == null || !parent.isDirectory()) {
            return false;
        }
        try {
            return isSameOrDescendant(parent.getCanonicalPath(), child.getCanonicalPath());
        } catch (IOException e) {
            return false;
        }
    }

    static boolean deleteRecursive(File target, SymlinkCheck symlinkCheck) {
        if (target == null) return false;
        boolean exists = symlinkCheck != null ? symlinkCheck.existsNoFollow(target) : target.exists();
        if (!exists) return false;
        boolean isLink = symlinkCheck != null && symlinkCheck.isSymlink(target);
        if (isLink) {
            return target.delete();
        }
        if (target.isDirectory()) {
            File[] children = target.listFiles();
            if (children != null) {
                for (File child : children) {
                    if (!deleteRecursive(child, symlinkCheck)) {
                        return false;
                    }
                }
            }
        }
        return target.delete();
    }

    static File createUniqueEntry(File parent, String cleanName, boolean wantDir) throws IOException {
        if (parent == null || !parent.isDirectory()) {
            throw new FileNotFoundException("Invalid parent directory");
        }
        if (!isValidDisplayName(cleanName)) {
            throw new FileNotFoundException("Invalid displayName: " + cleanName);
        }
        String name = cleanName.trim();
        String parentCanon = parent.getCanonicalPath();

        String base = name;
        String ext = "";
        if (!wantDir) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && dot < name.length() - 1) {
                base = name.substring(0, dot);
                ext = name.substring(dot);
            }
        }

        for (int attempt = 0; attempt <= MAX_DISAMBIGUATION_ATTEMPTS; attempt++) {
            String candidateName;
            if (attempt == 0) {
                candidateName = name;
            } else {
                String suffix = " (" + attempt + ")" + ext;
                int suffixBytes = suffix.getBytes(StandardCharsets.UTF_8).length;
                if (suffixBytes >= MAX_FILENAME_UTF8_BYTES) {
                    throw new IOException("Filename extension too long: " + name);
                }
                int maxBaseBytes = MAX_FILENAME_UTF8_BYTES - suffixBytes;
                String truncatedBase = truncateUtf8(base, maxBaseBytes);
                if (truncatedBase.isEmpty()) {
                    truncatedBase = "file";
                }
                candidateName = truncatedBase + suffix;
                if (!isValidDisplayName(candidateName)) {
                    throw new IOException("Could not construct valid unique name for: " + name);
                }
            }

            File candidate = new File(parent, candidateName);
            String candCanon = candidate.getCanonicalPath();
            if (!isSameOrDescendant(parentCanon, candCanon) || candCanon.equals(parentCanon)) {
                throw new FileNotFoundException("Path escapes parent: " + candidateName);
            }

            if (wantDir) {
                if (candidate.mkdir()) {
                    return candidate;
                }
                if (!parent.canWrite()) {
                    throw new IOException("Parent directory is not writable: " + parent);
                }
            } else {
                if (candidate.createNewFile()) {
                    return candidate;
                }
            }
        }

        throw new IOException("Could not create unique entry for: " + name);
    }

    static File safeRename(File src, String cleanName, SameFileCheck sameFileCheck) throws IOException {
        if (src == null) {
            throw new FileNotFoundException("Source file is null");
        }
        if (!isValidDisplayName(cleanName)) {
            throw new FileNotFoundException("Invalid displayName: " + cleanName);
        }
        String trimmed = cleanName.trim();
        if (src.getName().equals(trimmed)) {
            return null;
        }
        File parent = src.getParentFile();
        if (parent == null || !parent.isDirectory()) {
            throw new FileNotFoundException("Missing parent for " + src.getName());
        }
        File dst = new File(parent, trimmed);
        String parentCanon = parent.getCanonicalPath();
        String dstCanon = dst.getCanonicalPath();
        if (!isSameOrDescendant(parentCanon, dstCanon) || dstCanon.equals(parentCanon)) {
            throw new FileNotFoundException("Path escapes parent: " + trimmed);
        }

        if (dst.exists()) {
            boolean isCaseOnlySameFile = src.getName().equalsIgnoreCase(trimmed)
                    && sameFileCheck != null
                    && sameFileCheck.isSameFile(src, dst);
            if (!isCaseOnlySameFile) {
                throw new FileNotFoundException("Target already exists: " + trimmed);
            }
            File tmp = null;
            for (int i = 0; i < 16; i++) {
                File candidate = new File(parent, ".rjtmp." + UUID.randomUUID().toString());
                if (!candidate.exists()) {
                    tmp = candidate;
                    break;
                }
            }
            if (tmp == null) {
                throw new IOException("Could not allocate temporary name for rename");
            }
            if (!src.renameTo(tmp)) {
                throw new IOException("Could not rename " + src.getName() + " to temporary sibling");
            }
            if (!tmp.renameTo(dst)) {
                tmp.renameTo(src);
                throw new IOException("Could not complete case-only rename to " + trimmed);
            }
            if (tmp.exists() && sameFileCheck.isSameFile(tmp, dst)) {
                tmp.delete();
            }
            return dst;
        }

        if (!src.renameTo(dst)) {
            throw new IOException("Could not rename " + src.getName() + " to " + trimmed);
        }
        return dst;
    }
}
