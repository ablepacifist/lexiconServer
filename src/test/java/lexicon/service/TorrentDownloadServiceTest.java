package lexicon.service;

import lexicon.config.StorageProperties;
import lexicon.data.ITorrentDatabase;
import lexicon.logic.MediaManager;
import lexicon.logic.MediaManagerService;
import lexicon.object.MediaFile;
import lexicon.object.TorrentDownload;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.InOrder;
import org.mockito.MockitoAnnotations;

import java.io.IOException;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * The rules that matter for torrent downloads: never fetch anything but mp3/mp4, never
 * download without the VPN, and keep Lexicon and qBittorrent in step when media is deleted.
 */
class TorrentDownloadServiceTest {

    @Mock private QBittorrentClient qbittorrent;
    @Mock private ITorrentDatabase torrentDatabase;
    @Mock private MediaManagerService mediaManager;
    @Mock private MediaManager mediaManagerImpl;
    @Mock private WslDiskUsageService diskUsageService;
    @Mock private VpnStatusService vpnStatus;
    @Mock private BrowserVideoConverter videoConverter;

    private StorageProperties storageProperties;
    private TorrentDownloadService service;

    private static final String HASH = "0123456789abcdef0123456789abcdef01234567";

    @BeforeEach
    void setUp() throws IOException {
        MockitoAnnotations.openMocks(this);
        storageProperties = new StorageProperties();
        when(qbittorrent.isConfigured()).thenReturn(true);
        when(vpnStatus.tunnelAddress()).thenReturn("10.2.0.2");
        when(diskUsageService.listPhysicalDriveVolumes()).thenReturn(List.of());
        service = new TorrentDownloadService(qbittorrent, torrentDatabase, mediaManager, mediaManagerImpl,
                storageProperties, diskUsageService, vpnStatus, videoConverter, "//host/share/torrents", 3, 20);
    }

    private void healthy() {
        when(qbittorrent.health(anyString())).thenReturn(
                new QBittorrentClient.Health(true, true, "10.2.0.2", ""));
    }

    private QBittorrentClient.TorrentInfo info(String state, double progress) {
        return new QBittorrentClient.TorrentInfo(HASH, "Some Torrent", state, progress, 100,
                0, 0, "lexi-tag", "//host/share/torrents", 0);
    }

    private TorrentDownloadService.TorrentRequest magnetRequest() {
        TorrentDownloadService.TorrentRequest request = new TorrentDownloadService.TorrentRequest();
        request.userId = 7;
        request.urlOrMagnet = "magnet:?xt=urn:btih:" + HASH + "&dn=Some+Torrent";
        return request;
    }

    // ── the mp3/mp4 rule ─────────────────────────────────────────────────────────────

    @Test
    void onlyMp3Mp4AndMkvAreAccepted() {
        assertTrue(TorrentDownloadService.allowed("song.mp3"));
        assertTrue(TorrentDownloadService.allowed("Movie.MP4"));
        assertTrue(TorrentDownloadService.allowed("disc 1/02 - track.mp3"));
        assertTrue(TorrentDownloadService.allowed("Season 1/Show - S01E01.mkv"));

        assertFalse(TorrentDownloadService.allowed("movie.avi"));
        assertFalse(TorrentDownloadService.allowed("subs.srt"));
        assertFalse(TorrentDownloadService.allowed("cover.jpg"));
        assertFalse(TorrentDownloadService.allowed("readme.nfo"));
        assertFalse(TorrentDownloadService.allowed("song.flac"));
        assertFalse(TorrentDownloadService.allowed("archive.rar"));
        // An unfinished qBittorrent part file must not be mistaken for a finished mp3.
        assertFalse(TorrentDownloadService.allowed("song.mp3.!qB"));
        // Not a real extension, just a name that mentions one.
        assertFalse(TorrentDownloadService.allowed("mp3 collection/notes.txt"));
        assertFalse(TorrentDownloadService.allowed("episode.mkv.!qB"));
    }

    @Test
    void onlyMkvIsConverted() {
        assertTrue(TorrentDownloadService.needsConversion("Show - S01E01.MKV"));
        assertFalse(TorrentDownloadService.needsConversion("movie.mp4"));
        assertFalse(TorrentDownloadService.needsConversion("song.mp3"));
    }

    @Test
    void everythingThatIsNotMp3OrMp4IsDeselectedBeforeTheTorrentStarts() throws Exception {
        healthy();
        when(qbittorrent.byTag(anyString())).thenReturn(List.of(info("stoppedDL", 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "album/01.mp3", 5_000_000, 1, 0),
                new QBittorrentClient.TorrentFile(1, "album/cover.jpg", 50_000, 1, 0),
                new QBittorrentClient.TorrentFile(2, "album/02.mp3", 6_000_000, 1, 0),
                new QBittorrentClient.TorrentFile(3, "album/notes.nfo", 1_000, 1, 0),
                new QBittorrentClient.TorrentFile(4, "extras/clip.mp4", 20_000_000, 1, 0)));

        service.submit(magnetRequest());

        ArgumentCaptor<List<Integer>> deselected = ArgumentCaptor.forClass(List.class);
        verify(qbittorrent).setFilePriority(eq(HASH), deselected.capture(), eq(0));
        assertEquals(List.of(1, 3), deselected.getValue(), "only the non-media files");
        // Order matters: deselect first, start second, or unwanted bytes hit the disk.
        InOrder order = inOrder(qbittorrent);
        order.verify(qbittorrent).setFilePriority(eq(HASH), anyList(), eq(0));
        order.verify(qbittorrent).start(HASH);
    }

    @Test
    void aTorrentWithNoMediaIsRemovedWithItsData() throws Exception {
        healthy();
        when(qbittorrent.byTag(anyString())).thenReturn(List.of(info("stoppedDL", 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "linux.iso", 900_000_000, 1, 0),
                new QBittorrentClient.TorrentFile(1, "readme.txt", 500, 1, 0)));

        TorrentDownloadService.TorrentRejected rejected = assertThrows(
                TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));

        assertTrue(rejected.getMessage().contains(".mp3"), rejected.getMessage());
        verify(qbittorrent).delete(HASH, true);
        verify(qbittorrent, never()).start(anyString());
        verify(torrentDatabase).updateStatus(eq(HASH), eq(TorrentDownload.Status.FAILED), anyString());
    }

    // ── the VPN rule ─────────────────────────────────────────────────────────────────

    @Test
    void nothingIsQueuedWhileQbittorrentIsDown() throws Exception {
        when(qbittorrent.health(any())).thenReturn(new QBittorrentClient.Health(
                false, false, "", "qBittorrent isn't running. Start it at the desktop."));

        TorrentDownloadService.TorrentRejected rejected = assertThrows(
                TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));

        assertTrue(rejected.getMessage().contains("isn't running"));
        verify(qbittorrent, never()).addTorrentUrl(anyString(), anyString(), anyString());
    }

    @Test
    void nothingIsQueuedWhenQbittorrentIsNotBoundToTheTunnel() throws Exception {
        // The real leak: the client is up but listening on the ordinary connection.
        when(qbittorrent.health(any())).thenReturn(new QBittorrentClient.Health(
                true, false, "192.168.1.4", "qBittorrent is bound to 192.168.1.4 but the VPN tunnel is 10.2.0.2."));

        assertThrows(TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));
        verify(qbittorrent, never()).addTorrentUrl(anyString(), anyString(), anyString());
        verify(qbittorrent, never()).addTorrentFile(any(), anyString(), anyString(), anyString());
    }

    @Test
    void aUserIsLimitedToAFewAtOnce() throws Exception {
        healthy();
        when(torrentDatabase.countActiveForUser(7)).thenReturn(3);

        TorrentDownloadService.TorrentRejected rejected = assertThrows(
                TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));

        assertTrue(rejected.getMessage().contains("3 torrents"));
        verify(qbittorrent, never()).addTorrentUrl(anyString(), anyString(), anyString());
    }

    // ── input validation ─────────────────────────────────────────────────────────────

    @Test
    void magnetsAndTorrentLinksAreAccepted() {
        assertEquals(HASH, TorrentDownloadService.validateUrlOrMagnet("magnet:?xt=urn:btih:" + HASH));
        assertEquals(HASH, TorrentDownloadService.validateUrlOrMagnet(
                "magnet:?dn=Name&xt=urn:btih:" + HASH.toUpperCase() + "&tr=udp://tracker:80"));
        // Base32 hashes are still in the wild.
        assertNotNull(TorrentDownloadService.validateUrlOrMagnet(
                "magnet:?xt=urn:btih:ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"));
        // An http link to a .torrent has no hash to extract yet.
        assertNull(TorrentDownloadService.validateUrlOrMagnet("https://archive.org/download/item/item.torrent"));
    }

    @Test
    void badLinksAreRefused() {
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet(""));
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet("not a link"));
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet("ftp://example.com/x.torrent"));
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet("magnet:?xt=urn:btih:tooshort"));
        // Server-side request forgery: the same guard the yt-dlp path uses. Refused as a
        // rejection with its reason, so the user gets a 400 and a message, not a bare 500.
        TorrentDownloadService.TorrentRejected loopback = assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet("http://127.0.0.1:36568/api/media"));
        assertTrue(loopback.getMessage().contains("private or local"));
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateUrlOrMagnet("http://192.168.1.4/x.torrent"));
    }

    @Test
    void aBase32MagnetHashIsReadAsTheHexHashQbittorrentUses() {
        assertEquals(HASH, TorrentDownloadService.validateUrlOrMagnet(
                "magnet:?xt=urn:btih:AERUKZ4JVPG66AJDIVTYTK6N54ASGRLH"));
    }

    // ── duplicates ───────────────────────────────────────────────────────────────────

    /** A small but complete .torrent; its info hash was computed independently with Python. */
    private static byte[] sampleTorrent() {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        out.writeBytes("d8:announce14:udp://t.est:804:infod6:lengthi5e4:name8:song.mp312:piece lengthi16384e6:pieces20:"
                .getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        for (int i = 0; i < 20; i++) {
            out.write(i);
        }
        out.writeBytes("e7:comment1:xe".getBytes(java.nio.charset.StandardCharsets.US_ASCII));
        return out.toByteArray();
    }

    private static final String SAMPLE_HASH = "0b7dde06434ba8c822ceef9204e12675f9a63689";

    @Test
    void aTorrentFilesHashIsTheSha1OfItsInfoDictionary() {
        assertEquals(SAMPLE_HASH, TorrentDownloadService.infoHashOf(sampleTorrent()));
    }

    @Test
    void anUnreadableTorrentFileHasNoHashRatherThanAnError() {
        assertNull(TorrentDownloadService.infoHashOf("d8:announce...e".getBytes()));
        assertNull(TorrentDownloadService.infoHashOf("d4:infoi3ee".getBytes()));
        assertNull(TorrentDownloadService.infoHashOf("d9999:infoe".getBytes()));
        // Deep nesting must not overflow the stack.
        byte[] nested = new byte[500_000];
        nested[0] = 'd';
        java.util.Arrays.fill(nested, 1, nested.length, (byte) 'l');
        assertNull(TorrentDownloadService.infoHashOf(nested));
    }

    @Test
    void aMagnetLexiconAlreadyHasIsRefusedBeforeQbittorrentSeesIt() throws Exception {
        healthy();
        TorrentDownload existing = new TorrentDownload(HASH, "lexi-old", "magnet", "Some Torrent", 7, null, false);
        existing.setStatus(TorrentDownload.Status.DOWNLOADING);
        when(torrentDatabase.find(HASH)).thenReturn(Optional.of(existing));

        TorrentDownloadService.TorrentRejected e = assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> service.submit(magnetRequest()));

        assertTrue(e.getMessage().contains("already in your torrent list (downloading)"));
        verify(qbittorrent, never()).addTorrentUrl(anyString(), anyString(), anyString());
        verify(torrentDatabase, never()).save(any());
    }

    @Test
    void anotherPlayersFailedTorrentIsRefusedBeforeQbittorrentSeesIt() throws Exception {
        healthy();
        TorrentDownload existing = new TorrentDownload(SAMPLE_HASH, "lexi-old", "file:x.torrent", "song", 8, null, false);
        existing.setStatus(TorrentDownload.Status.FAILED);
        when(torrentDatabase.find(SAMPLE_HASH)).thenReturn(Optional.of(existing));
        TorrentDownloadService.TorrentRequest request = new TorrentDownloadService.TorrentRequest();
        request.userId = 7;
        request.torrentFile = sampleTorrent();
        request.filename = "x.torrent";

        TorrentDownloadService.TorrentRejected e = assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> service.submit(request));

        assertTrue(e.getMessage().contains("Remove it from your torrent list"));
        verify(qbittorrent, never()).addTorrentFile(any(), anyString(), anyString(), anyString());
    }

    @Test
    void aPlayersOwnFailedTorrentCanBeAddedAgainWithoutDeletingAnyData() throws Exception {
        healthy();
        TorrentDownload failed = new TorrentDownload(HASH, "lexi-old", "magnet", "Some Torrent", 7, null, false);
        failed.setStatus(TorrentDownload.Status.FAILED);
        when(torrentDatabase.find(HASH)).thenReturn(Optional.of(failed));
        when(torrentDatabase.findImportedFiles(HASH)).thenReturn(List.of());
        when(qbittorrent.byTag(anyString())).thenReturn(List.of(info("stoppedDL", 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "episode.mkv", 5_000_000, 1, 0)));

        service.submit(magnetRequest());

        // Only the failed entry goes; qBittorrent's copy is never deleted.
        verify(torrentDatabase).delete(HASH);
        verify(qbittorrent, never()).delete(anyString(), anyBoolean());
        verify(torrentDatabase).save(any());
        verify(qbittorrent).start(HASH);
    }

    @Test
    void aFailedTorrentWithFilesInTheLibraryKeepsItsEntry() throws Exception {
        healthy();
        TorrentDownload failed = new TorrentDownload(HASH, "lexi-old", "magnet", "Some Torrent", 7, null, false);
        failed.setStatus(TorrentDownload.Status.FAILED);
        when(torrentDatabase.find(HASH)).thenReturn(Optional.of(failed));
        when(torrentDatabase.findImportedFiles(HASH))
                .thenReturn(List.of(new TorrentDownload.ImportedFile(HASH, 0, 42, "videos/a.mp4")));

        assertThrows(TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));

        verify(torrentDatabase, never()).delete(anyString());
        verify(qbittorrent, never()).addTorrentUrl(anyString(), anyString(), anyString());
    }

    @Test
    void aTorrentAlreadyInQbittorrentIsTakenOverAsItIs() throws Exception {
        healthy();
        // Added at the desktop first: qBittorrent refuses the duplicate with a 409.
        doThrow(new IOException("qBittorrent answered 409: Conflict"))
                .when(qbittorrent).addTorrentUrl(anyString(), anyString(), anyString());
        when(qbittorrent.byTag(anyString())).thenReturn(List.of());
        when(qbittorrent.byHashes(List.of(HASH))).thenReturn(List.of(new QBittorrentClient.TorrentInfo(
                HASH, "Some Torrent", "downloading", 0.4, 100, 0, 0, "", "//other/drive/complete", 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "episode.mkv", 5_000_000, 1, 0.4),
                new QBittorrentClient.TorrentFile(1, "episode.nfo", 1_000, 1, 1.0)));

        TorrentDownload download = service.submit(magnetRequest());

        assertEquals(HASH, download.getInfoHash());
        verify(torrentDatabase).save(any());
        verify(qbittorrent).setFilePriority(HASH, List.of(1), 0);
        verify(qbittorrent).start(HASH);
    }

    @Test
    void aRefusedAddIsStillRefusedWhenQbittorrentDoesNotHaveTheTorrent() throws Exception {
        healthy();
        doThrow(new IOException("qBittorrent answered 415: Unsupported"))
                .when(qbittorrent).addTorrentUrl(anyString(), anyString(), anyString());
        when(qbittorrent.byHashes(anyList())).thenReturn(List.of());

        TorrentDownloadService.TorrentRejected rejected = assertThrows(
                TorrentDownloadService.TorrentRejected.class, () -> service.submit(magnetRequest()));

        assertTrue(rejected.getMessage().contains("would not accept it"), rejected.getMessage());
        verify(torrentDatabase, never()).save(any());
    }

    @Test
    void aLinkToATorrentLexiconAlreadyHasIsTakenBackOutWithoutItsFiles() throws Exception {
        healthy();
        // qBittorrent took it as new: only the tag this submit gave it.
        when(qbittorrent.byTag(anyString())).thenAnswer(call -> List.of(new QBittorrentClient.TorrentInfo(
                HASH, "Some Torrent", "stoppedDL", 0, 100, 0, 0, call.getArgument(0), "//host/share/torrents", 0)));
        TorrentDownload existing = new TorrentDownload(HASH, "lexi-old", "https://x", "Some Torrent", 7, null, false);
        existing.setStatus(TorrentDownload.Status.COMPLETED);
        when(torrentDatabase.find(HASH)).thenReturn(Optional.of(existing));
        TorrentDownloadService.TorrentRequest request = new TorrentDownloadService.TorrentRequest();
        request.userId = 7;
        request.urlOrMagnet = "https://archive.org/download/item/item.torrent";

        assertThrows(TorrentDownloadService.TorrentRejected.class, () -> service.submit(request));

        // The earlier download's files may share the save folder, so they stay.
        verify(qbittorrent).delete(HASH, false);
        verify(qbittorrent, never()).delete(HASH, true);
        verify(torrentDatabase, never()).save(any());
    }

    @Test
    void onlyPlausibleTorrentFilesAreAccepted() {
        TorrentDownloadService.validateTorrentFile("d8:announce...e".getBytes());

        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateTorrentFile("<html>nope</html>".getBytes()));
        assertThrows(TorrentDownloadService.TorrentRejected.class,
                () -> TorrentDownloadService.validateTorrentFile(new byte[2 * 1024 * 1024]));
    }

    // ── delete symmetry ──────────────────────────────────────────────────────────────

    @Test
    void deletingAnOrdinaryUploadTouchesNoTorrent() {
        when(torrentDatabase.findByMediaFileId(42)).thenReturn(Optional.empty());

        service.onMediaDeleted(mediaFile(42));

        verifyNoInteractions(qbittorrent);
        verify(torrentDatabase, never()).deleteImportedFile(anyString(), anyInt());
    }

    @Test
    void deletingOneFileOfSeveralKeepsTheTorrentSeeding() throws Exception {
        when(torrentDatabase.findByMediaFileId(42))
                .thenReturn(Optional.of(new TorrentDownload.ImportedFile(HASH, 0, 42, "music/a.mp3")));
        when(torrentDatabase.findImportedFiles(HASH))
                .thenReturn(List.of(new TorrentDownload.ImportedFile(HASH, 1, 43, "music/b.mp3")));

        service.onMediaDeleted(mediaFile(42));

        verify(torrentDatabase).deleteImportedFile(HASH, 0);
        verify(qbittorrent, never()).delete(anyString(), anyBoolean());
        verify(torrentDatabase, never()).delete(anyString());
    }

    @Test
    void deletingTheLastFileRemovesTheTorrentAndItsData() throws Exception {
        when(torrentDatabase.findByMediaFileId(42))
                .thenReturn(Optional.of(new TorrentDownload.ImportedFile(HASH, 0, 42, "music/a.mp3")));
        when(torrentDatabase.findImportedFiles(HASH)).thenReturn(List.of());

        service.onMediaDeleted(mediaFile(42));

        verify(torrentDatabase).deleteImportedFile(HASH, 0);
        verify(qbittorrent).delete(HASH, true);
        verify(torrentDatabase).delete(HASH);
    }

    @Test
    void onlyTheOwnerCanRemoveATorrent() throws Exception {
        TorrentDownload download = new TorrentDownload(HASH, "tag", "magnet:...", "Some Torrent", 7, null, false);
        when(torrentDatabase.find(HASH)).thenReturn(Optional.of(download));

        assertFalse(service.remove(HASH, 99), "another user must not be able to cancel it");
        verify(qbittorrent, never()).delete(anyString(), anyBoolean());

        assertTrue(service.remove(HASH, 7));
        verify(qbittorrent).delete(HASH, true);
        verify(torrentDatabase).delete(HASH);
    }

    private MediaFile mediaFile(int id) {
        MediaFile file = new MediaFile();
        file.setId(id);
        return file;
    }

    // ── importing ────────────────────────────────────────────────────────────────────

    @Test
    void aFinishedTorrentWhoseFilesWereNotThereYetIsImportedOnALaterTick() throws Exception {
        java.nio.file.Path saved = java.nio.file.Files.createTempDirectory("torrent-save");
        java.nio.file.Files.write(saved.resolve("episode.mp4"), new byte[]{1});
        TorrentDownload stuck = new TorrentDownload(HASH, "lexi-tag", "magnet:?xt=urn:btih:" + HASH,
                "Some Torrent", 7, "VIDEO", false);
        // An earlier tick found no files and left it here.
        stuck.setStatus(TorrentDownload.Status.IMPORTING);
        when(torrentDatabase.findActive()).thenReturn(List.of(stuck));
        when(qbittorrent.byHashes(anyList())).thenReturn(List.of(new QBittorrentClient.TorrentInfo(
                HASH, "Some Torrent", "stalledUP", 1.0, 100, 0, 0, "lexi-tag", saved.toString(), 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "episode.mp4", 1, 1, 1.0)));
        when(torrentDatabase.findImportedFiles(HASH)).thenReturn(List.of());
        MediaFile media = new MediaFile();
        media.setId(42);
        when(mediaManager.importLinkedFile(any(), anyInt(), anyString(), anyString(), anyBoolean(), anyString(), any()))
                .thenReturn(new MediaManagerService.ImportedMedia(media, true));

        service.reconcile();

        verify(mediaManager).importLinkedFile(eq(saved.resolve("episode.mp4")), eq(7), anyString(), anyString(),
                anyBoolean(), eq("VIDEO"), any());
        verify(torrentDatabase).updateStatus(HASH, TorrentDownload.Status.COMPLETED, null);
    }

    /** A finished one-file .mkv torrent in its own save folder, waiting to be imported. */
    private java.nio.file.Path finishedMkvTorrent() throws Exception {
        java.nio.file.Path torrents = java.nio.file.Files.createTempDirectory("torrents");
        java.nio.file.Path saved = java.nio.file.Files.createDirectories(torrents.resolve("complete"));
        java.nio.file.Files.write(saved.resolve("Show - S01E01.mkv"), new byte[]{1});
        TorrentDownload importing = new TorrentDownload(HASH, "lexi-tag", "magnet:?xt=urn:btih:" + HASH,
                "Show", 7, "VIDEO", false);
        importing.setStatus(TorrentDownload.Status.IMPORTING);
        when(torrentDatabase.findActive()).thenReturn(List.of(importing));
        when(qbittorrent.byHashes(anyList())).thenReturn(List.of(new QBittorrentClient.TorrentInfo(
                HASH, "Show", "stalledUP", 1.0, 100, 0, 0, "lexi-tag", saved.toString(), 0)));
        when(qbittorrent.files(HASH)).thenReturn(List.of(
                new QBittorrentClient.TorrentFile(0, "Show - S01E01.mkv", 1, 1, 1.0)));
        when(torrentDatabase.findImportedFiles(HASH)).thenReturn(List.of());
        return saved;
    }

    private static void waitFor(java.util.function.BooleanSupplier condition) throws InterruptedException {
        for (int attempt = 0; attempt < 200 && !condition.getAsBoolean(); attempt++) {
            Thread.sleep(25);
        }
        assertTrue(condition.getAsBoolean(), "timed out");
    }

    @Test
    void anMkvIsConvertedThenItsMp4IsImportedAndTheMkvKeepsSeeding() throws Exception {
        java.nio.file.Path saved = finishedMkvTorrent();
        java.nio.file.Path mkv = saved.resolve("Show - S01E01.mkv");
        java.nio.file.Path mp4 = TorrentDownloadService.convertedCopyOf(saved, HASH,
                new QBittorrentClient.TorrentFile(0, "Show - S01E01.mkv", 1, 1, 1.0));
        doAnswer(call -> {
            java.nio.file.Path target = call.getArgument(1);
            java.nio.file.Files.createDirectories(target.getParent());
            java.nio.file.Files.write(target, new byte[]{2});
            return null;
        }).when(videoConverter).convert(any(), any());
        MediaFile media = new MediaFile();
        media.setId(42);
        when(mediaManager.importLinkedFile(any(), anyInt(), anyString(), anyString(), anyBoolean(), anyString(), any()))
                .thenReturn(new MediaManagerService.ImportedMedia(media, true));

        service.reconcile();
        // First tick: the conversion is queued, nothing is imported, and the torrent waits.
        waitFor(() -> java.nio.file.Files.exists(mp4));
        verify(videoConverter).convert(mkv, mp4);
        verify(mediaManager, never()).importLinkedFile(any(), anyInt(), anyString(), anyString(), anyBoolean(), anyString(), any());
        verify(torrentDatabase, never()).updateStatus(eq(HASH), eq(TorrentDownload.Status.COMPLETED), any());

        // Let the conversion thread finish forgetting the key before the next tick.
        Thread.sleep(100);
        service.reconcile();

        verify(mediaManager).importLinkedFile(eq(mp4), eq(7), eq("Show - S01E01"), anyString(),
                anyBoolean(), eq("VIDEO"), any());
        verify(torrentDatabase).recordImportedFile(eq(HASH), eq(0), eq(42), any());
        verify(torrentDatabase).updateStatus(HASH, TorrentDownload.Status.COMPLETED, null);
        assertTrue(java.nio.file.Files.exists(mkv), "the .mkv stays for qBittorrent to seed");
        assertFalse(java.nio.file.Files.exists(mp4), "the waiting copy goes once the library has it");
        verify(videoConverter, times(1)).convert(any(), any());
    }

    @Test
    void aConversionThatFailsIsReportedRatherThanWaitedForForever() throws Exception {
        finishedMkvTorrent();
        doThrow(new IOException("ffmpeg could not convert Show - S01E01.mkv: Invalid data"))
                .when(videoConverter).convert(any(), any());

        service.reconcile();
        waitFor(() -> mockingDetails(videoConverter).getInvocations().size() == 1);
        Thread.sleep(100);
        service.reconcile();

        verify(torrentDatabase).updateStatus(eq(HASH), eq(TorrentDownload.Status.FAILED),
                contains("Invalid data"));
        verify(mediaManager, never()).importLinkedFile(any(), anyInt(), anyString(), anyString(), anyBoolean(), anyString(), any());
    }

    @Test
    void theConvertedCopyWaitsBesideTheSaveFolderOnTheSameDrive() {
        java.nio.file.Path saved = java.nio.file.Paths.get("//host/share/lexicon-storage/torrents/complete");
        java.nio.file.Path copy = TorrentDownloadService.convertedCopyOf(saved, HASH,
                new QBittorrentClient.TorrentFile(3, "Show/Season 1/Show - S01E04.mkv", 1, 1, 1.0));

        assertEquals(java.nio.file.Paths.get("//host/share/lexicon-storage/torrents/converted/" + HASH + "/3/Show - S01E04.mp4"),
                copy);
    }
}
