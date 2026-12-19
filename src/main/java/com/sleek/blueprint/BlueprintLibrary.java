package com.sleek.blueprint;

import com.sleek.SleekClient;
import net.fabricmc.loader.api.FabricLoader;
import com.mojang.blaze3d.Blaze3D;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.stream.Stream;

public class BlueprintLibrary {

    public record BlueprintEntry(String name, String format, long sizeBytes, Path path) {
        public String formattedSize() {
            if (sizeBytes < 1024) return sizeBytes + " B";
            if (sizeBytes < 1024 * 1024) return String.format(Locale.US, "%.1f KB", sizeBytes / 1024.0);
            return String.format(Locale.US, "%.1f MB", sizeBytes / (1024.0 * 1024.0));
        }
    }

    private static final Path SCHEMATICS_DIR = FabricLoader.getInstance()
            .getGameDir()
            .resolve("schematics");

    private static final List<BlueprintEntry> entries = new ArrayList<>();
    private static BlueprintEntry selected = null;

    public static Path getSchematicsDir() {
        try {
            Files.createDirectories(SCHEMATICS_DIR);
        } catch (IOException e) {
            SleekClient.LOGGER.warn("Could not create schematics directory {}: {}", SCHEMATICS_DIR, e.getMessage());
        }
        return SCHEMATICS_DIR;
    }

    public static void refresh() {
        entries.clear();
        Path dir = getSchematicsDir();
        try (Stream<Path> stream = Files.list(dir)) {
            stream.filter(Files::isRegularFile).forEach(path -> {
                String fileName = path.getFileName().toString();
                String lower = fileName.toLowerCase(Locale.ROOT);
                if (lower.endsWith(".litematic") || lower.endsWith(".schem") || lower.endsWith(".nbt")) {
                    String format = lower.endsWith(".litematic") ? "LITEMATIC"
                            : (lower.endsWith(".schem") ? "SCHEM" : "NBT");
                    String cleanName = fileName.substring(0, fileName.lastIndexOf('.'));
                    long size = 0;
                    try {
                        size = Files.size(path);
                    } catch (IOException ignored) {
                    }
                    entries.add(new BlueprintEntry(cleanName, format, size, path));
                }
            });
        } catch (IOException e) {
            SleekClient.LOGGER.warn("Could not list schematics directory {}: {}", dir, e.getMessage());
        }
        entries.sort(Comparator.comparing(e -> e.name().toLowerCase(Locale.ROOT)));

        if (selected != null && entries.stream().noneMatch(e -> e.path().equals(selected.path()))) {
            selected = null;
        }
    }

    public static List<BlueprintEntry> getEntries() {
        return Collections.unmodifiableList(entries);
    }

    public static BlueprintEntry getSelected() {
        return selected;
    }

    public static void setSelected(BlueprintEntry entry) {
        selected = entry;
    }

    public static void openFolder() {
        Blaze3D.openPath(getSchematicsDir());
    }
}