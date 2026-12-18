package app.pocketlink;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Pure deletion-safety policy (PocketLink 0.6.0).
 * Protects external sender originals, files outside PocketLink's managed home folder,
 * and shared-URI collisions (e.g. same-name files referenced by multiple records).
 * Zero Android framework imports so every branch is testable on a standard JVM.
 */
final class DeleteGuard {

    static final String DEFAULT_REL_PREFIX = "Download/随传";

    static final class BatchPlan {
        final List<ChatMessage> deletable = new ArrayList<>();
        final List<ChatMessage> protectedOutgoing = new ArrayList<>();
        final List<ChatMessage> skippedUnsavedOrUnmanaged = new ArrayList<>();

        int totalSelected() {
            return deletable.size() + protectedOutgoing.size() + skippedUnsavedOrUnmanaged.size();
        }
    }

    interface EligibilityChecker {
        boolean canDeleteManagedFile(ChatMessage msg);
    }

    private DeleteGuard() {
    }

    /**
     * Checks whether a single saved URI is owned by PocketLink's managed storage and safe to delete.
     *
     * @param isIncoming              must be true (outgoing records always refer to external originals)
     * @param externalSource          must be false
     * @param scheme                  URI scheme (must be "content")
     * @param authority               URI authority ("media" or SAF provider authority)
     * @param mediaRelativePath       for MediaStore ("media"): RELATIVE_PATH column (may be null)
     * @param isDocumentUri           whether DocumentsContract.isDocumentUri is true
     * @param documentId              for SAF: document ID from DocumentsContract.getDocumentId
     * @param persistedWritableTrees  set of "authority|treeDocId" for persisted writable SAF tree permissions
     * @param uriRefCount             how many AutoSave index entries point to this exact URI (must be == 1)
     */
    static boolean isSafeManagedFile(boolean isIncoming,
                                     boolean externalSource,
                                     String scheme,
                                     String authority,
                                     String mediaRelativePath,
                                     boolean isDocumentUri,
                                     String documentId,
                                     Set<String> persistedWritableTrees,
                                     int uriRefCount) {
        if (!isIncoming || externalSource) {
            return false;
        }
        if (uriRefCount != 1) {
            return false;
        }
        if (!"content".equals(scheme) || authority == null || authority.isEmpty()) {
            return false;
        }
        if ("media".equals(authority)) {
            return isManagedMediaRelativePath(mediaRelativePath);
        }
        if (isDocumentUri && documentId != null && !documentId.isEmpty() && persistedWritableTrees != null) {
            String prefix = authority + "|";
            for (String entry : persistedWritableTrees) {
                if (entry == null || !entry.startsWith(prefix)) continue;
                String treeDocId = entry.substring(prefix.length());
                if (isDocumentInsideTree(documentId, treeDocId)) {
                    return true;
                }
            }
        }
        return false;
    }

    /** True if a MediaStore RELATIVE_PATH is inside Download/随传 (exact or slash-terminated). */
    static boolean isManagedMediaRelativePath(String relPath) {
        if (relPath == null || relPath.trim().isEmpty()) {
            return false;
        }
        String norm = relPath.replace('\\', '/').trim();
        while (norm.startsWith("/")) norm = norm.substring(1);
        while (norm.endsWith("/")) norm = norm.substring(0, norm.length() - 1);
        return norm.equals(DEFAULT_REL_PREFIX)
                || norm.toLowerCase(Locale.ROOT).equals(DEFAULT_REL_PREFIX.toLowerCase(Locale.ROOT));
    }

    /**
     * Checks that a SAF documentId sits directly inside treeDocId (not the tree root itself
     * and not a sibling with a shared prefix like "foo" vs "foobar").
     */
    static boolean isDocumentInsideTree(String documentId, String treeDocId) {
        if (documentId == null || treeDocId == null || treeDocId.isEmpty()) {
            return false;
        }
        if (documentId.equals(treeDocId)) {
            return false;
        }
        if (documentId.contains("..")) {
            return false;
        }
        if (treeDocId.endsWith(":") || treeDocId.endsWith("/")) {
            return documentId.startsWith(treeDocId) && documentId.length() > treeDocId.length();
        }
        return documentId.startsWith(treeDocId + "/");
    }

    /** Splits selected messages into deletable managed files vs protected/skipped entries. */
    static BatchPlan planBatchDelete(List<ChatMessage> selected, EligibilityChecker checker) {
        BatchPlan plan = new BatchPlan();
        if (selected == null) return plan;
        for (ChatMessage m : selected) {
            if (m == null) continue;
            if (m.isOutgoing() || m.externalSource) {
                plan.protectedOutgoing.add(m);
            } else if (checker != null && checker.canDeleteManagedFile(m)) {
                plan.deletable.add(m);
            } else {
                plan.skippedUnsavedOrUnmanaged.add(m);
            }
        }
        return plan;
    }
}
