package com.example.wechatlightning.service;

import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Iterator;
import java.util.Locale;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.MemoryCacheImageOutputStream;

import com.example.wechatlightning.config.StorageProperties;

import org.springframework.stereotype.Service;

@Service
public class WechatImageService {

    private final StorageProperties storageProperties;

    public WechatImageService(StorageProperties storageProperties) {
        this.storageProperties = storageProperties;
    }

    public Path prepareCoverMaterial(Path imagePath) {
        return prepare(imagePath, "cover", 1_900_000, 900, 900);
    }

    public Path prepareArticleImage(Path imagePath) {
        return prepare(imagePath, "article", 950_000, 900, 900);
    }

    private Path prepare(Path imagePath, String suffix, int maxBytes, int maxWidth, int maxHeight) {
        try {
            if (Files.size(imagePath) <= maxBytes && isJpegOrPng(imagePath)) {
                return imagePath;
            }

            BufferedImage source = ImageIO.read(imagePath.toFile());
            if (source == null) {
                throw new ExternalServiceException("【微信公众平台 / 图片处理】无法读取图片文件：" + imagePath.getFileName());
            }

            BufferedImage current = scaleToFit(source, maxWidth, maxHeight);
            byte[] encoded = null;
            float quality = 0.88f;
            for (int round = 0; round < 8; round++) {
                encoded = encodeJpeg(current, quality);
                if (encoded.length <= maxBytes) {
                    break;
                }
                if (quality > 0.58f) {
                    quality -= 0.10f;
                } else {
                    current = scaleToFit(current, Math.max(360, (int) (current.getWidth() * 0.85)),
                            Math.max(360, (int) (current.getHeight() * 0.85)));
                }
            }

            if (encoded == null || encoded.length > maxBytes) {
                throw new ExternalServiceException("【微信公众平台 / 图片处理】图片压缩后仍超过限制："
                        + (encoded == null ? 0 : encoded.length) + " bytes");
            }

            Path directory = Path.of(storageProperties.resolvedGeneratedImagesDir());
            Files.createDirectories(directory);
            String baseName = baseName(imagePath.getFileName().toString());
            Path target = directory.resolve(baseName + "_" + suffix + "_wechat.jpg");
            Files.write(target, encoded);
            return target;
        } catch (IOException ex) {
            throw new ExternalServiceException("【微信公众平台 / 图片处理】图片压缩失败：" + ex.getMessage(), ex);
        }
    }

    private boolean isJpegOrPng(Path imagePath) {
        String filename = imagePath.getFileName().toString().toLowerCase(Locale.ROOT);
        return filename.endsWith(".jpg") || filename.endsWith(".jpeg") || filename.endsWith(".png");
    }

    private BufferedImage scaleToFit(BufferedImage source, int maxWidth, int maxHeight) {
        double ratio = Math.min(1.0, Math.min((double) maxWidth / source.getWidth(), (double) maxHeight / source.getHeight()));
        int width = Math.max(1, (int) Math.round(source.getWidth() * ratio));
        int height = Math.max(1, (int) Math.round(source.getHeight() * ratio));

        BufferedImage rgb = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        Graphics2D graphics = rgb.createGraphics();
        try {
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
            graphics.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setColor(java.awt.Color.WHITE);
            graphics.fillRect(0, 0, width, height);
            graphics.drawImage(source, 0, 0, width, height, null);
        } finally {
            graphics.dispose();
        }
        return rgb;
    }

    private byte[] encodeJpeg(BufferedImage image, float quality) throws IOException {
        Iterator<ImageWriter> writers = ImageIO.getImageWritersByFormatName("jpg");
        if (!writers.hasNext()) {
            throw new IOException("JPEG writer unavailable");
        }
        ImageWriter writer = writers.next();
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
                MemoryCacheImageOutputStream imageOutput = new MemoryCacheImageOutputStream(output)) {
            ImageWriteParam params = writer.getDefaultWriteParam();
            params.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            params.setCompressionQuality(Math.max(0.35f, Math.min(0.95f, quality)));
            writer.setOutput(imageOutput);
            writer.write(null, new IIOImage(image, null, null), params);
            imageOutput.flush();
            return output.toByteArray();
        } finally {
            writer.dispose();
        }
    }

    private String baseName(String filename) {
        int dot = filename.lastIndexOf('.');
        return dot <= 0 ? filename : filename.substring(0, dot);
    }
}
