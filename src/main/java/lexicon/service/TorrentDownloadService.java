package lexicon.service;

import jakarta.annotation.PostConstruct;
import jakarta.annotation.PreDestroy;
import lexicon.config.StorageProperties;
import lexicon.data.ITorrentDatabase;
import lexicon.logic.MediaManager;
import lexicon.logic.MediaManagerService;
import lexicon.object.MediaFile;
import lexicon.object.TorrentDownload;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Downloads torrents into Lexicon through the local qBittorrent, which runs bound to the
 * Proton VPN tunnel.
 */
@Service
public class TorrentDownloadService implements MediaManager.TorrentCleanup {

    private static final Logger log = LoggerFactory.getLogger(TorrentDownloadService.class);

    /** The only extensions that are ever downloaded or imported. */
    private static final List<String> ALLOWED_EXTENSIONS = List.of(".mp3", ".mp4", ".mkv");

    /** Downloaded, but browsers can't be counted on to play them, so an .mp4 copy is imported. */
    private static final List<String> CONVERTED_EXTENSIONS = List.of(".mkv");

    /** Beside qBittorrent's save folder, so a converted copy is on the same drive as its source. */
    private static final String CONVERTED_FOLDER = "converted";

    private static final Pattern MAGNET =
            Pattern.compile("^magnet:\\?.*xt=urn:btih:([0-9A-Fa-f]{40}|[A-Z2-7]{32}).*", Pattern.CASE_INSENSITIVE);

    /** A .torrent is a bencoded dictionary, so it always starts with 'd'. */
    private static final int MAX_TORRENT_FILE_BYTES = 1024 * 1024;

    /** How long a magnet may sit without metadata before we give up on it. */
    private static final Duration METADATA_TIMEOUT = Duration.ofMinutes(10);

    private final QBittorrentClient qbittorrent;
    private final ITorrentDatabase torrentDatabase;
    private final MediaManagerService mediaManager;
    private final MediaManager mediaManagerImpl;
    private final StorageProperties storageProperties;
    private final WslDiskUsageService diskUsageService;
    private final VpnStatusService vpnStatus;
    private final BrowserVideoConverter videoConverter;

    /**
     * One conversion at a time, off the reconciler's thread: converting a 4K episode takes most
     * of an hour, and the reconciler must go on reporting progress meanwhile.
     */
    private final ExecutorService conversions = Executors.newSingleThreadExecutor(work -> {
        Thread thread = new Thread(work, "torrent-video-conversion");
        thread.setDaemon(true);
        return thread;
    });

    /** Files queued or being converted, as "hash#fileIndex". */
    private final Set<String> converting = ConcurrentHashMap.newKeySet();

    /** Conversions that failed since the server started, "hash#fileIndex" to the reason. */
    private final Map<String, String> conversionFailures = new ConcurrentHashMap<>();

    private final String saveRoot;
    private final int maxActivePerUser;
    private final long minFreeBytes;

    /** Live progress, rebuilt from qBittorrent on every poll. Hash → latest view. */
    private final Map<String, QBittorrentClient.TorrentInfo> progress = new ConcurrentHashMap<>();

    /** Guards the reconciler against overlapping runs when an import takes a while. */
    private volatile boolean reconciling;


    private volatile boolean categoryEnsured;

    @Autowired
    public TorrentDownloadService(QBittorrentClient qbittorrent, ITorrentDatabase torrentDatabase,
                                  MediaManagerService mediaManager, MediaManager mediaManagerImpl,
                                  StorageProperties storageProperties, WslDiskUsageService diskUsageService,
                                  VpnStatusService vpnStatus, BrowserVideoConverter videoConverter,
                                  @Value("${torrent.save-root:}") String saveRoot,
                                  @Value("${torrent.max-active-per-user:3}") int maxActivePerUser,
                                  @Value("${torrent.min-free-gb:20}") long minFreeGb) {
        this.qbittorrent = qbittorrent;
        this.torrentDatabase = torrentDatabase;
        this.mediaManager = mediaManager;
        this.mediaManagerImpl = mediaManagerImpl;
        this.storageProperties = storageProperties;
        this.diskUsageService = diskUsageService;
        this.vpnStatus = vpnStatus;
        this.videoConverter = videoConverter;
        this.saveRoot = (saveRoot == null || saveRoot.isBlank())
                ? storageProperties.getBasePath() + "/torrents/complete"
                : saveRoot.trim();
        this.maxActivePerUser = maxActivePerUser;
        this.minFreeBytes = minFreeGb * 1024L * 1024L * 1024L;
    }

    @PostConstruct
    void register() {
        // Wired here rather than in MediaManager's constructor because the dependency runs
        // both ways: deletes call into this service, imports call back into the manager.
        mediaManagerImpl.setTorrentCleanup(this);
        ensureCategory();
    }

    /**
     * Idempotent, and does nothing while qBittorrent is unreachable — the usual case at
     * startup, since qBittorrent is launched by hand once Proton is connected. Logged when
     * it does not take: a category that never gets created is otherwise invisible until the
     * first download lands somewhere unexpected.
     */
    private void ensureCategory() {
        if (categoryEnsured || !qbittorrent.isConfigured()) {
            return;
        }
        categoryEnsured = qbittorrent.ensureCategory(saveRoot);
        if (!categoryEnsured) {
            log.info("qBittorrent category '{}' not created yet (qBittorrent unreachable?);"
                    + " will retry on the next submit", QBittorrentClient.CATEGORY);
        }
    }

    @PreDestroy
    void stop() {
        mediaManagerImpl.setTorrentCleanup(null);
        conversions.shutdownNow();
    }

    // ── status ───────────────────────────────────────────────────────────────────────

    /** Whether a torrent can be queued right now, and why not when it cannot. */
    public QBittorrentClient.Health health() {
        return qbittorrent.health(vpnStatus.tunnelAddress());
    }

    // ── submitting ───────────────────────────────────────────────────────────────────

    public static class TorrentRequest {
        public byte[] torrentFile;
        public String filename;
        public String urlOrMagnet;
        public int userId;
        public String title;
        public String description;
        public boolean isPublic;
    }

    /** Raised for anything the user can fix: bad input, no space, too many downloads. */
    public static class TorrentRejected extends RuntimeException {
        public TorrentRejected(String message) {
            super(message);
        }
    }

    /**
     * Adds a torrent, chooses its files, and starts it. Returns once it is downloading;
     * importing happens later, in the reconciler.
     */
    public TorrentDownload submit(TorrentRequest request) {
        QBittorrentClient.Health health = health();
        if (!health.usable()) {
            throw new TorrentRejected(health.message());
        }
        if (torrentDatabase.countActiveForUser(request.userId) >= maxActivePerUser) {
            throw new TorrentRejected("You already have " + maxActivePerUser
                    + " torrents downloading. Wait for one to finish.");
        }
        requireFreeSpace(0);
        // qBittorrent is up — this is the first chance to create the category if the server
        // started before it, which is the normal order here.
        ensureCategory();

        String tag = "lexi-" + UUID.randomUUID();
        boolean isFile = request.torrentFile != null && request.torrentFile.length > 0;
        // Known up front for a magnet or a .torrent file; an http(s) link's hash only once
        // qBittorrent has fetched it.
        String knownHash;
        if (isFile) {
            validateTorrentFile(request.torrentFile);
            knownHash = infoHashOf(request.torrentFile);
        } else {
            knownHash = validateUrlOrMagnet(request.urlOrMagnet);
        }
        if (knownHash != null) {
            torrentDatabase.find(knownHash).ifPresent(existing -> forgetFailedOrRefuse(existing, request.userId));
        }

        try {
            if (isFile) {
                qbittorrent.addTorrentFile(request.torrentFile,
                        request.filename == null || request.filename.isBlank() ? "upload.torrent" : request.filename,
                        saveRoot, tag);
            } else {
                qbittorrent.addTorrentUrl(request.urlOrMagnet.trim(), saveRoot, tag);
            }
        } catch (IOException e) {
            // qBittorrent refuses a torrent it already has (409), such as one added at the desktop.
            // Lexicon then takes that one over as it is: awaitRegistration finds it by its hash.
            if (!alreadyInQbittorrent(knownHash)) {
                throw new TorrentRejected("qBittorrent would not accept it: " + e.getMessage());
            }
            log.info("Torrent {} was already in qBittorrent; Lexicon takes it over", knownHash);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new TorrentRejected("Interrupted while adding the torrent");
        }

        QBittorrentClient.TorrentInfo added = awaitRegistration(tag, knownHash);
        if (knownHash == null) {
            Optional<TorrentDownload> existing = torrentDatabase.find(added.hash());
            if (existing.isPresent() && isRetryableFailure(existing.get(), request.userId)) {
                torrentDatabase.delete(added.hash());
            } else if (existing.isPresent()) {
                // A link to a torrent Lexicon already tracks. Saving it again would hit the
                // primary key. When qBittorrent took it as a new torrent (only our tag on it),
                // take that copy back out; the files on disk may be the earlier download's.
                if (tag.equals(added.tags().trim())) {
                    discard(added.hash(), false);
                }
                throw alreadyAdded(existing.get());
            }
        }
        TorrentDownload download = new TorrentDownload(
                added.hash(), tag,
                request.torrentFile != null ? "file:" + request.filename : request.urlOrMagnet,
                added.name().isBlank() ? "torrent" : added.name(),
                request.userId, null, request.isPublic);
        download.setDisplayName(titleFor(request, added));
        torrentDatabase.save(download);
        progress.put(added.hash(), added);

        // Metadata may not have arrived yet for a magnet; the reconciler picks the files as
        // soon as it does. Either way the torrent stays stopped until they are chosen.
        try {
            if (!added.awaitingMetadata()) {
                chooseFilesAndStart(download, added.hash());
            }
        } catch (TorrentRejected e) {
            throw e;
        } catch (Exception e) {
            fail(download, "Could not choose files: " + e.getMessage());
            throw new TorrentRejected(e.getMessage());
        }
        return download;
    }

    /**
     * Keeps only the allowed extensions, then starts the download. The torrent is removed
     * outright when it contains nothing we would take.
     */
    private void chooseFilesAndStart(TorrentDownload download, String hash)
            throws IOException, InterruptedException {
        List<QBittorrentClient.TorrentFile> files = qbittorrent.files(hash);
        List<Integer> unwanted = new ArrayList<>();
        long wantedBytes = 0;
        int wantedCount = 0;
        for (QBittorrentClient.TorrentFile file : files) {
            if (allowed(file.name())) {
                wantedBytes += file.size();
                wantedCount++;
            } else {
                unwanted.add(file.index());
            }
        }

        if (wantedCount == 0) {
            discard(hash, true);
            torrentDatabase.updateStatus(hash, TorrentDownload.Status.FAILED,
                    "That torrent has no .mp3, .mp4 or .mkv files, so there was nothing to download.");
            throw new TorrentRejected("That torrent has no .mp3, .mp4 or .mkv files.");
        }
        // A converted .mp4 is about as large as the .mkv it comes from, and both are kept.
        long convertedBytes = files.stream()
                .filter(file -> needsConversion(file.name()))
                .mapToLong(QBittorrentClient.TorrentFile::size)
                .sum();
        requireFreeSpace(wantedBytes + convertedBytes);

        // Deselect before starting, so unwanted files are never written at all.
        qbittorrent.setFilePriority(hash, unwanted, 0);
        qbittorrent.start(hash);
        torrentDatabase.updateStatus(hash, TorrentDownload.Status.DOWNLOADING, null);
    }

    // ── reconciling ──────────────────────────────────────────────────────────────────

    /**
     * Follows qBittorrent and acts on changes: picks files once a magnet's metadata lands,
     * imports finished torrents, and records failures. qBittorrent is the source of truth,
     * so this survives a server restart with nothing lost.
     */
    @Scheduled(fixedRate = 5000)
    public void reconcile() {
        if (reconciling || !qbittorrent.isConfigured()) {
            return;
        }
        List<TorrentDownload> active = torrentDatabase.findActive();
        if (active.isEmpty()) {
            progress.clear();
            return;
        }
        reconciling = true;
        try {
            Map<String, QBittorrentClient.TorrentInfo> live = qbittorrent
                    .byHashes(active.stream().map(TorrentDownload::getInfoHash).collect(Collectors.toList()))
                    .stream()
                    .collect(Collectors.toMap(QBittorrentClient.TorrentInfo::hash, info -> info, (a, b) -> a));
            progress.keySet().retainAll(live.keySet());
            progress.putAll(live);

            for (TorrentDownload download : active) {
                QBittorrentClient.TorrentInfo info = live.get(download.getInfoHash());
                if (info == null) {
                    // Gone from qBittorrent: removed at the desktop, or never registered.
                    fail(download, "The torrent is no longer in qBittorrent.");
                    continue;
                }
                advance(download, info);
            }
        } catch (Exception e) {
            // qBittorrent being closed is normal here; the next tick picks things up.
            log.warn("Torrent reconcile skipped: {}", e.getMessage());
        } finally {
            reconciling = false;
        }
    }

    private void advance(TorrentDownload download, QBittorrentClient.TorrentInfo info) {
        try {
            if (info.errored()) {
                fail(download, "qBittorrent reported an error for this torrent.");
                return;
            }
            if (download.getStatus() == TorrentDownload.Status.PREPARING) {
                if (info.awaitingMetadata()) {
                    if (download.getAddedAt() != null
                            && download.getAddedAt().plus(METADATA_TIMEOUT).isBefore(LocalDateTime.now())) {
                        discard(download.getInfoHash(), true);
                        fail(download, "No peers answered with the torrent's details.");
                    }
                    return;
                }
                chooseFilesAndStart(download, download.getInfoHash());
                return;
            }
            // IMPORTING too: when none of the files were in the save folder yet (qBittorrent
            // still moving them, or a move that failed), importFinished leaves the torrent
            // IMPORTING to be tried again. Checking DOWNLOADING alone meant it never was, and
            // the finished download never reached the library.
            TorrentDownload.Status status = download.getStatus();
            if (info.complete() && (status == TorrentDownload.Status.DOWNLOADING
                    || status == TorrentDownload.Status.IMPORTING)) {
                if (status == TorrentDownload.Status.DOWNLOADING) {
                    torrentDatabase.updateStatus(download.getInfoHash(), TorrentDownload.Status.IMPORTING, null);
                }
                importFinished(download, info);
            }
        } catch (TorrentRejected e) {
            fail(download, e.getMessage());
        } catch (Exception e) {
            fail(download, e.getMessage() == null ? e.toString() : e.getMessage());
        }
    }

    /**
     * Hard-links every finished wanted file into Lexicon. An .mkv is first converted to an .mp4
     * on the conversion thread; the torrent stays IMPORTING, and a later tick imports the .mp4
     * once it is ready.*/
    private void importFinished(TorrentDownload download, QBittorrentClient.TorrentInfo info)
            throws IOException, InterruptedException {
        String hash = download.getInfoHash();
        List<QBittorrentClient.TorrentFile> files = qbittorrent.files(hash);
        List<TorrentDownload.ImportedFile> already = torrentDatabase.findImportedFiles(hash);
        Path root = Paths.get(info.savePath().isBlank() ? saveRoot : info.savePath());

        boolean movedAny = false;
        int imported = 0;
        int stillConverting = 0;
        List<String> notConverted = new ArrayList<>();
        for (QBittorrentClient.TorrentFile file : files) {
            if (!file.wanted() || !file.complete() || !allowed(file.name())) {
                continue;
            }
            if (already.stream().anyMatch(f -> f.fileIndex() == file.index())) {
                imported++;
                continue;
            }
            Path source = root.resolve(file.name().replace('/', java.io.File.separatorChar));
            if (!Files.exists(source)) {
                log.warn("Torrent file missing on disk, skipping: {}", source);
                continue;
            }

            Path importFrom = source;
            boolean converted = needsConversion(file.name());
            if (converted) {
                String key = hash + "#" + file.index();
                String failure = conversionFailures.get(key);
                if (failure != null) {
                    notConverted.add(failure);
                    continue;
                }
                Path convertedCopy = convertedCopyOf(root, hash, file);
                if (converting.contains(key) || !Files.exists(convertedCopy)) {
                    if (converting.add(key)) {
                        conversions.submit(() -> convert(key, source, convertedCopy));
                    }
                    stillConverting++;
                    continue;
                }
                importFrom = convertedCopy;
            }

            String mediaType = file.name().toLowerCase(Locale.ROOT).endsWith(".mp3") ? "MUSIC" : "VIDEO";
            MediaManagerService.ImportedMedia result = mediaManager.importLinkedFile(
                    importFrom, download.getAddedBy(),
                    titleForFile(download, file.name()),
                    "Imported from a torrent",
                    download.isPublic(), mediaType,
                    download.getSource());
            torrentDatabase.recordImportedFile(hash, file.index(),
                    result.mediaFile().getId(), result.mediaFile().getFilePath());
            if (converted) {
                // The library now has the .mp4 under its own name; the waiting-room name goes.
                removeConvertedCopy(importFrom);
            } else {
                movedAny |= !result.hardLinked();
            }
            imported++;
        }

        if (stillConverting > 0) {
            return; // Stays IMPORTING; the next tick imports what has finished converting.
        }
        if (imported == 0 && notConverted.isEmpty()) {
            return; // Nothing finished yet after all; try again next tick.
        }
        if (imported == 0) {
            fail(download, notConverted.get(0));
            return;
        }
        List<String> notes = new ArrayList<>();
        if (movedAny) {
            notes.add("Imported by moving the files, so this torrent can no longer seed.");
        }
        if (!notConverted.isEmpty()) {
            notes.add(notConverted.size() + " file(s) could not be converted to .mp4. " + notConverted.get(0));
        }
        torrentDatabase.updateStatus(hash, TorrentDownload.Status.COMPLETED,
                notes.isEmpty() ? null : String.join(" ", notes));
    }

    /** Runs on the conversion thread. Remembers a failure so the reconciler stops waiting for it. */
    private void convert(String key, Path source, Path convertedCopy) {
        try {
            videoConverter.convert(source, convertedCopy);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (Exception e) {
            log.error("Could not convert {}: {}", source, e.getMessage());
            conversionFailures.put(key, e.getMessage() == null ? e.toString() : e.getMessage());
        } finally {
            converting.remove(key);
        }
    }

    /**
     * Where the .mp4 made from a torrent's .mkv waits to be imported: a "converted" folder beside
     * qBittorrent's save folder, so it is on the same drive and importing it is a hard link.
     */
    static Path convertedCopyOf(Path saveFolder, String hash, QBittorrentClient.TorrentFile file) {
        String name = file.name().substring(file.name().lastIndexOf('/') + 1);
        String withoutExtension = name.contains(".") ? name.substring(0, name.lastIndexOf('.')) : name;
        Path torrentsFolder = saveFolder.toAbsolutePath().getParent();
        return torrentsFolder.resolve(CONVERTED_FOLDER).resolve(hash).resolve(String.valueOf(file.index()))
                .resolve(withoutExtension + ".mp4");
    }

    private void removeConvertedCopy(Path convertedCopy) {
        try {
            Files.deleteIfExists(convertedCopy);
            Files.deleteIfExists(convertedCopy.getParent());
            Files.deleteIfExists(convertedCopy.getParent().getParent());
        } catch (IOException e) {
            // A folder still holding another file of the torrent stays; it goes with the last one.
            log.debug("Converted copy folder kept: {}", e.getMessage());
        }
    }

    // ── deleting ─────────────────────────────────────────────────────────────────────

    /**
     * Called when a Lexicon media file is deleted. Removes that file's hard link, and when
     * it was the torrent's last imported file, removes the torrent and its data too.
     */
    @Override
    public void onMediaDeleted(MediaFile mediaFile) {
        Optional<TorrentDownload.ImportedFile> link = torrentDatabase.findByMediaFileId(mediaFile.getId());
        if (link.isEmpty()) {
            return; // An ordinary upload: nothing torrent-related to do.
        }
        TorrentDownload.ImportedFile imported = link.get();
        torrentDatabase.deleteImportedFile(imported.infoHash(), imported.fileIndex());

        List<TorrentDownload.ImportedFile> remaining = torrentDatabase.findImportedFiles(imported.infoHash());
        if (remaining.isEmpty()) {
            // The last one: the torrent has no reason to exist any more, and its own copy of
            // the data goes with it.
            discard(imported.infoHash(), true);
            torrentDatabase.delete(imported.infoHash());
            progress.remove(imported.infoHash());
        }
    }

    /** Cancel or remove a torrent on the user's behalf, data included. */
    public boolean remove(String infoHash, int userId) {
        Optional<TorrentDownload> found = torrentDatabase.find(infoHash);
        if (found.isEmpty() || found.get().getAddedBy() != userId) {
            return false;
        }
        discard(infoHash, true);
        torrentDatabase.delete(infoHash);
        progress.remove(infoHash);
        return true;
    }

    private void discard(String infoHash, boolean deleteFiles) {
        try {
            qbittorrent.delete(infoHash, deleteFiles);
        } catch (IOException e) {
            log.error("Could not remove torrent {} from qBittorrent: {}", infoHash, e.getMessage());
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    // ── listing ──────────────────────────────────────────────────────────────────────

    /** What the clients poll: this user's torrents, newest first, with live progress. */
    public List<Map<String, Object>> listForUser(int userId, int limit) {
        List<Map<String, Object>> out = new ArrayList<>();
        for (TorrentDownload download : torrentDatabase.findRecentByUser(userId, limit)) {
            QBittorrentClient.TorrentInfo info = progress.get(download.getInfoHash());
            Map<String, Object> row = new java.util.LinkedHashMap<>();
            row.put("infoHash", download.getInfoHash());
            row.put("name", download.getDisplayName());
            row.put("status", download.getStatus().name());
            row.put("error", download.getError());
            row.put("addedAt", download.getAddedAt() == null ? null : download.getAddedAt().toString());
            row.put("percent", info == null ? (download.getStatus() == TorrentDownload.Status.COMPLETED ? 100 : 0)
                    : (int) Math.round(info.progress() * 100));
            row.put("downloadSpeed", info == null ? 0 : info.downloadSpeed());
            row.put("eta", info == null ? 0 : info.eta());
            row.put("stalled", info != null && info.stalled());
            row.put("mediaFileIds", torrentDatabase.findImportedFiles(download.getInfoHash()).stream()
                    .map(TorrentDownload.ImportedFile::mediaFileId).collect(Collectors.toList()));
            out.add(row);
        }
        return out;
    }

    // ── helpers ──────────────────────────────────────────────────────────────────────

    static boolean allowed(String filename) {
        String name = filename.toLowerCase(Locale.ROOT);
        // qBittorrent marks partial files .!qB; those are not finished files anyway.
        return ALLOWED_EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    static boolean needsConversion(String filename) {
        String name = filename.toLowerCase(Locale.ROOT);
        return CONVERTED_EXTENSIONS.stream().anyMatch(name::endsWith);
    }

    static void validateTorrentFile(byte[] data) {
        if (data.length > MAX_TORRENT_FILE_BYTES) {
            throw new TorrentRejected("That .torrent file is too large to be real.");
        }
        if (data.length < 2 || data[0] != 'd') {
            throw new TorrentRejected("That does not look like a .torrent file.");
        }
    }

    /**
     * @return the info hash when the input was a magnet, else null
     */
    static String validateUrlOrMagnet(String input) {
        if (input == null || input.isBlank()) {
            throw new TorrentRejected("Give a .torrent file, a magnet link, or a link to a .torrent.");
        }
        String trimmed = input.trim();
        java.util.regex.Matcher magnet = MAGNET.matcher(trimmed);
        if (magnet.matches()) {
            String hash = magnet.group(1);
            // qBittorrent and the database use the 40-character hex form.
            return hash.length() == 32 ? base32ToHex(hash) : hash.toLowerCase(Locale.ROOT);
        }
        if (trimmed.toLowerCase(Locale.ROOT).startsWith("http://")
                || trimmed.toLowerCase(Locale.ROOT).startsWith("https://")) {
            // Same guard the yt-dlp path uses: no loopback, no LAN, no link-local. Its
            // messages are written for the user, so they go back as a rejection, not a 500.
            try {
                lexicon.utils.UrlSafety.requirePublicHttpUrl(trimmed);
            } catch (IllegalArgumentException e) {
                throw new TorrentRejected(e.getMessage());
            }
            return null;
        }
        throw new TorrentRejected("Only magnet links and http(s) links to a .torrent are accepted.");
    }

    /** Waits for qBittorrent to register the add, which is not instant. */
    private QBittorrentClient.TorrentInfo awaitRegistration(String tag, String magnetHash) {
        for (int attempt = 0; attempt < 20; attempt++) {
            try {
                List<QBittorrentClient.TorrentInfo> byTag = qbittorrent.byTag(tag);
                if (!byTag.isEmpty()) {
                    return byTag.get(0);
                }
                if (magnetHash != null) {
                    // A magnet already in qBittorrent keeps its original tags, so fall back
                    // to the hash from the link itself.
                    List<QBittorrentClient.TorrentInfo> byHash = qbittorrent.byHashes(List.of(magnetHash));
                    if (!byHash.isEmpty()) {
                        return byHash.get(0);
                    }
                }
                Thread.sleep(250);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            } catch (IOException e) {
                throw new TorrentRejected("qBittorrent stopped answering: " + e.getMessage());
            }
        }
        throw new TorrentRejected("qBittorrent did not confirm the torrent in time. "
                + "Check your torrent list in a minute before adding it again.");
    }

    /**
     * A player adding a torrent of theirs that failed again gets a fresh try: the failed entry is
     * forgotten, and nothing in qBittorrent is touched. Anything else Lexicon already has is refused.
     */
    private void forgetFailedOrRefuse(TorrentDownload existing, int userId) {
        if (!isRetryableFailure(existing, userId)) {
            throw alreadyAdded(existing);
        }
        torrentDatabase.delete(existing.getInfoHash());
    }

    /**
     * The same player's failed torrent with no files in the library. One that imported files keeps
     * its entry, because deleting it would cut those files off from the torrent that seeds them.
     */
    private boolean isRetryableFailure(TorrentDownload existing, int userId) {
        return existing.getStatus() == TorrentDownload.Status.FAILED
                && existing.getAddedBy() == userId
                && torrentDatabase.findImportedFiles(existing.getInfoHash()).isEmpty();
    }

    private boolean alreadyInQbittorrent(String hash) {
        if (hash == null) {
            return false;
        }
        try {
            return !qbittorrent.byHashes(List.of(hash)).isEmpty();
        } catch (IOException e) {
            return false;
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return false;
        }
    }

    /** The refusal for a torrent Lexicon already has, finished or not. */
    private static TorrentRejected alreadyAdded(TorrentDownload existing) {
        if (existing.getStatus() == TorrentDownload.Status.FAILED) {
            return new TorrentRejected("That torrent was added before and failed. "
                    + "Remove it from your torrent list, then add it again.");
        }
        return new TorrentRejected("That torrent is already in your torrent list ("
                + existing.getStatus().name().toLowerCase(Locale.ROOT) + ").");
    }


    static String infoHashOf(byte[] torrent) {
        try {
            if (torrent.length < 2 || torrent[0] != 'd') {
                return null;
            }
            int i = 1;
            while (torrent[i] != 'e') {
                int keyEnd = bencodeStringEnd(torrent, i);
                int colon = indexOf(torrent, (byte) ':', i);
                String key = new String(torrent, colon + 1, keyEnd - colon - 1, StandardCharsets.US_ASCII);
                int valueEnd = bencodeValueEnd(torrent, keyEnd);
                if (key.equals("info")) {
                    if (torrent[keyEnd] != 'd') {
                        return null;
                    }
                    MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
                    sha1.update(torrent, keyEnd, valueEnd - keyEnd);
                    return HexFormat.of().formatHex(sha1.digest());
                }
                i = valueEnd;
            }
            return null;
        } catch (RuntimeException | NoSuchAlgorithmException e) {
            return null; // Truncated or not bencode at all.
        }
    }

    /**
     * The index just past the bencoded value starting at {@code start}. A loop with a depth
     * count rather than recursion, so a file of nested lists cannot overflow the stack.
     */
    private static int bencodeValueEnd(byte[] data, int start) {
        int i = start;
        int depth = 0;
        do {
            byte c = data[i];
            if (c == 'l' || c == 'd') {
                depth++;
                i++;
            } else if (c == 'e') {
                depth--;
                i++;
            } else if (c == 'i') {
                i = indexOf(data, (byte) 'e', i) + 1;
            } else {
                i = bencodeStringEnd(data, i);
            }
        } while (depth > 0);
        if (depth < 0) {
            throw new IllegalArgumentException("Unbalanced bencode");
        }
        return i;
    }

    /** The index just past a bencoded string ({@code <length>:<bytes>}) starting at {@code start}. */
    private static int bencodeStringEnd(byte[] data, int start) {
        int colon = indexOf(data, (byte) ':', start);
        long end = colon + 1L + Long.parseLong(new String(data, start, colon - start, StandardCharsets.US_ASCII));
        if (colon == start || end < colon + 1L || end > data.length) {
            throw new IllegalArgumentException("Bad bencode string");
        }
        return (int) end;
    }

    private static int indexOf(byte[] data, byte wanted, int from) {
        for (int i = from; i < data.length; i++) {
            if (data[i] == wanted) {
                return i;
            }
        }
        throw new IllegalArgumentException("Truncated bencode");
    }

    /** A 32-character base32 magnet hash as the 40-character hex form. */
    static String base32ToHex(String base32) {
        String alphabet = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567";
        byte[] out = new byte[20];
        int buffer = 0;
        int bits = 0;
        int index = 0;
        for (char c : base32.toUpperCase(Locale.ROOT).toCharArray()) {
            buffer = (buffer << 5) | alphabet.indexOf(c);
            bits += 5;
            if (bits >= 8) {
                out[index++] = (byte) (buffer >> (bits - 8));
                bits -= 8;
            }
        }
        return HexFormat.of().formatHex(out);
    }

    private void requireFreeSpace(long incomingBytes) {
        try {
             String base = saveRoot.replace('\\', '/');
            long free = diskUsageService.listPhysicalDriveVolumes().stream()
                    .filter(volume -> base.contains(volume.mountPoint))
                    .mapToLong(volume -> volume.freeBytes)
                    .findFirst()
                    .orElse(Long.MAX_VALUE);
            if (free != Long.MAX_VALUE && free - incomingBytes < minFreeBytes) {
                throw new TorrentRejected(String.format(
                        "Not enough room: %d GB free, and this would leave less than the %d GB reserve.",
                        free / (1024L * 1024 * 1024), minFreeBytes / (1024L * 1024 * 1024)));
            }
        } catch (IOException e) {
            // Disk reporting needs WSL; not a reason to refuse a download.
            log.warn("Could not check free space: {}", e.getMessage());
        }
    }

    private String titleFor(TorrentRequest request, QBittorrentClient.TorrentInfo info) {
        if (request.title != null && !request.title.isBlank()) {
            return request.title.trim();
        }
        return info.name().isBlank() ? "Torrent download" : info.name();
    }

    /** One media row per file, so each needs its own readable title. */
    private String titleForFile(TorrentDownload download, String pathInTorrent) {
        String filename = pathInTorrent.substring(pathInTorrent.lastIndexOf('/') + 1);
        String withoutExtension = filename.contains(".")
                ? filename.substring(0, filename.lastIndexOf('.'))
                : filename;
        String cleaned = withoutExtension.replace('_', ' ').replace('.', ' ').trim();
        return cleaned.isBlank() ? download.getDisplayName() : cleaned;
    }

    private void fail(TorrentDownload download, String message) {
        torrentDatabase.updateStatus(download.getInfoHash(), TorrentDownload.Status.FAILED, message);
        progress.remove(download.getInfoHash());
    }
}
