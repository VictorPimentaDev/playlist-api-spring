create table users (
    id            uuid primary key,
    email         varchar(254) not null unique check (email = lower(email)),
    password_hash text not null,
    created_at    timestamptz not null default now()
);

create table tracks (
    id               uuid primary key,
    owner_id         uuid not null references users (id),
    title            varchar(200) not null,
    artist           varchar(150) not null,
    album            varchar(150),
    duration_seconds integer check (duration_seconds between 1 and 86400),
    genre            varchar(50),
    version          bigint not null,
    created_at       timestamptz not null,
    updated_at       timestamptz not null
);

create index tracks_owner_created_idx on tracks (owner_id, created_at desc);

create table playlists (
    id          uuid primary key,
    owner_id    uuid not null references users (id),
    name        varchar(150) not null,
    description varchar(500),
    version     bigint not null,
    created_at  timestamptz not null,
    updated_at  timestamptz not null
);

create index playlists_owner_created_idx on playlists (owner_id, created_at desc);

-- Foreign keys have no cascade on purpose: a track in use and a non-empty playlist cannot be
-- deleted, even if a request races past the service-level check.
create table playlist_tracks (
    id          bigint generated always as identity primary key, -- also the playback order
    playlist_id uuid not null references playlists (id),
    track_id    uuid not null references tracks (id),
    unique (playlist_id, track_id)
);

create index playlist_tracks_track_idx on playlist_tracks (track_id);
