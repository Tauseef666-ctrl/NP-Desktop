import java.io.File;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import net.newpipe.app.service.VlcNativeLocator;
import uk.co.caprica.vlcj.factory.MediaPlayerFactory;
import uk.co.caprica.vlcj.player.base.MediaPlayer;
import uk.co.caprica.vlcj.player.base.MediaPlayerEventAdapter;

/**
 * Headless smoke test for the libVLC runtime that ships inside the application jar.
 *
 * The test runs with an empty XDG data directory, so VlcNativeLocator has to extract the
 * bundled runtime and libVLC has to decode the sample without any system VLC installation.
 */
public final class VlcBundleSmoke {
    public static void main(String[] args) throws Exception {
        if (args.length < 1) {
            System.err.println("usage: VlcBundleSmoke <media>");
            System.exit(2);
        }
        String media = args[0];
        File directory = VlcNativeLocator.INSTANCE.locate();
        File plugins = VlcNativeLocator.INSTANCE.pluginDirectory();
        System.out.println("locate()=" + directory);
        System.out.println("pluginDirectory()=" + plugins);
        if (directory == null || plugins == null) {
            System.out.println("RESULT no bundled libVLC");
            System.exit(1);
        }
        String dataHome = System.getenv("XDG_DATA_HOME");
        if (dataHome != null && !directory.getAbsolutePath().startsWith(dataHome)) {
            System.out.println("RESULT libVLC was not loaded from the bundled runtime");
            System.exit(1);
        }

        MediaPlayerFactory factory = new MediaPlayerFactory(
            "--no-video-title-show", "--vout=dummy", "--aout=dummy", "--quiet");
        MediaPlayer player = factory.mediaPlayers().newMediaPlayer();
        CountDownLatch latch = new CountDownLatch(1);
        player.events().addMediaPlayerEventListener(new MediaPlayerEventAdapter() {
            @Override public void timeChanged(MediaPlayer mp, long time) {
                if (time >= 1000L) latch.countDown();
            }
            @Override public void finished(MediaPlayer mp) { latch.countDown(); }
            @Override public void error(MediaPlayer mp) { latch.countDown(); }
        });
        boolean started = player.media().play(media);
        boolean played = latch.await(30L, TimeUnit.SECONDS);
        System.out.println("RESULT started=" + started + " played=" + played
            + " state=" + player.status().state() + " time=" + player.status().time());
        player.release();
        factory.release();
        System.exit(started && played ? 0 : 1);
    }
}
