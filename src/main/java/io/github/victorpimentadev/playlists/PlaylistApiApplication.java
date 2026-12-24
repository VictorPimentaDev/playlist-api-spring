package io.github.victorpimentadev.playlists;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

@SpringBootApplication
@ConfigurationPropertiesScan
public class PlaylistApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(PlaylistApiApplication.class, args);
    }
}
