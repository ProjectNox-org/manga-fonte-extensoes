# Keep type information for Suwayomi's dex2jar converter.
-keep,allowshrinking,allowobfuscation class !keiyoushi.source.model.LibConversionsKt,** { *; }

# This source does not supply these optional 1.7 fields. Remove the branches
# that reference types missing on Suwayomi during stack frame generation.
-assumevalues class keiyoushi.source.internal.AppSupport {
    boolean getChapterThumbnail() return false;
    boolean getChapterStats() return false;
    boolean getContentAccess() return false;
    boolean getRating() return false;
    boolean getStats() return false;
    boolean getTrackers() return false;
    boolean getExternalLinks() return false;
    boolean getExtraInfo() return false;
    boolean getReadingMode() return false;
    boolean getContentRating() return false;
}
