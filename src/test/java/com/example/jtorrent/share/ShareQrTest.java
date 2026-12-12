package com.example.jtorrent.share;

import static org.assertj.core.api.Assertions.assertThat;

import com.example.jtorrent.util.Base32;
import com.google.zxing.BinaryBitmap;
import com.google.zxing.MultiFormatReader;
import com.google.zxing.RGBLuminanceSource;
import com.google.zxing.common.HybridBinarizer;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.util.List;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ShareQrTest {

    private static String decode(BufferedImage image) throws Exception {
        int[] pixels = image.getRGB(0, 0, image.getWidth(), image.getHeight(), null, 0, image.getWidth());
        return new MultiFormatReader().decode(new BinaryBitmap(new HybridBinarizer(
                new RGBLuminanceSource(image.getWidth(), image.getHeight(), pixels)))).getText();
    }

    private static ShareLink link() {
        byte[] hash = new byte[20];
        byte[] node = new byte[32];
        java.util.Arrays.fill(hash, (byte) 7);
        java.util.Arrays.fill(node, (byte) 9);
        return ShareLink.of(hash, node, List.of(URI.create("https://relay.example.com"),
                URI.create("https://backup.example.org")), List.of("203.0.113.5:6881", "[2001:db8::1]:6881"),
                "Holiday ünï 日本 photos", 123456789, null);
    }

    @Test
    void theQrCodeDecodesBackToTheSameLink() throws Exception {
        String text = link().toPeerNexusUri();

        BufferedImage image = ShareQr.render(text, 480);

        assertThat(image).isNotNull();
        assertThat(image.getWidth()).isEqualTo(480);
        assertThat(image.getHeight()).isEqualTo(480);
        assertThat(decode(image)).isEqualTo(text);
        assertThat(ShareLink.parse(decode(image)).infoHash()).isEqualTo(link().infoHash());
    }

    @Test
    void thePngBytesDecodeToo() throws Exception {
        String text = link().toHttpsUri(URI.create("https://relay.example.com"));

        byte[] png = ShareQr.png(text, 400);

        assertThat(png).hasSizeGreaterThan(100);
        assertThat(decode(ImageIO.read(new ByteArrayInputStream(png)))).isEqualTo(text);
    }

    @Test
    void aPrivateLinkWithItsKeyStillFits() throws Exception {
        byte[] key = new byte[32];
        java.util.Arrays.fill(key, (byte) 3);
        ShareLink priv = ShareLink.of(link().infoHash(), link().nodeId(), link().relays(), link().addresses(), "p", 5,
                key);
        String text = priv.toPeerNexusUri();

        assertThat(text).contains("&k=" + Base32.encode(key));
        assertThat(decode(ShareQr.render(text, 600))).isEqualTo(text);
    }
}
