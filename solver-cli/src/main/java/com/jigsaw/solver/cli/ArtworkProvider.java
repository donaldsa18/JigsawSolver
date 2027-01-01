package com.jigsaw.solver.cli;

import java.io.IOException;

enum ArtworkProvider {
    RIJKSMUSEUM("rijksmuseum", "Rijksmuseum"), MET("met", "The Metropolitan Museum of Art");

    private final String cliName;
    private final String displayName;

    ArtworkProvider(String cliName, String displayName) {
        this.cliName = cliName;
        this.displayName = displayName;
    }

    String displayName() {
        return displayName;
    }

    static ArtworkProvider fromCliName(String name) {
        for (ArtworkProvider provider : values()) {
            if (provider.cliName.equals(name)) {
                return provider;
            }
        }
        throw new IllegalArgumentException("-artwork-source expects rijksmuseum or met");
    }

    DownloadedArtwork download(long seed, int rows, int columns, int scale) throws IOException {
        return switch (this) {
            case RIJKSMUSEUM -> new RijksArtworkClient().download(seed, rows, columns, scale);
            case MET -> new MetArtworkClient().download(seed, rows, columns, scale);
        };
    }
}
