# APPLICATION IDENTITY AND BRANDING

## Application Name

Nuvora

## Tagline

Your entertainment. Your universe.

## Brand Identity

Nuvora is a premium, modern, cross-platform media application that
brings movies, TV shows, Live TV and personal media libraries together
in one seamless experience.

The name Nuvora represents a new era of entertainment, inspired by
the concepts of a new horizon, innovation and exploration.

The brand should communicate:

- Simplicity
- Sophistication
- Speed
- Freedom
- Personalization
- Connectivity
- Privacy

## Product Naming

Use the following naming conventions consistently throughout the project:

- Nuvora — Main application
- Nuvora Server — Self-hosted backend
- Nuvora Dashboard — Web administration interface
- Nuvora Connect — Device pairing and synchronization
- Nuvora Live — Live TV and IPTV experience
- Nuvora Core — Shared application engine
- Nuvora Addons — Addon and extension ecosystem
- Nuvora Player — Integrated media player

## Visual Identity

Create a distinctive, minimalist and recognizable visual identity.

Default brand colors:

- Primary accent: #8B5CF6 — Electric Violet
- Secondary accent: #6366F1 — Indigo
- Highlight: #A78BFA — Soft Lavender
- Background: #09090F — Midnight Black
- Surface: #14141F — Dark Slate
- Elevated surface: #1C1C2A
- Primary text: #F5F5FA
- Secondary text: #A1A1B5
- Success: #22C55E
- Warning: #F59E0B
- Error: #EF4444

Use subtle violet-to-indigo gradients selectively.

All interface colors must use centralized design tokens and support
user-defined themes and accent colors.

## Logo Design

Create an original, recognizable logo based on a stylized letter N.

The logo should incorporate subtle visual references to:

- Motion
- Streaming
- Connectivity
- Flow
- Light

Design requirements:

- Minimalist geometric construction
- Clean silhouette
- Recognizable at small sizes
- Suitable for television interfaces
- Strong monochrome appearance
- No unnecessary complexity
- No generic play button as the primary logo
- No imitation of existing streaming service logos

Create reusable logo assets in SVG format and generate the required
platform-specific assets.

Include:

- Primary logo
- Wordmark
- Logo with wordmark
- Monochrome variants
- Light and dark variants
- Application icons
- Adaptive Android icons
- Apple platform icons
- Television banners
- Favicon
- Splash screen
- Subtle startup animation

## Typography

Use modern, highly readable typography.

Preferred fonts:

- Inter
- Geist
- Manrope
- Platform-native system fonts where appropriate

Ensure excellent readability across mobile, desktop and television.

## Naming Conventions

- Repository name: nuvora
- Project name: Nuvora
- Server executable: nuvora-server
- Client executable: nuvora
- Database name: nuvora
- Docker image name: nuvora-server
- Environment variable prefix: NUVORA\_
- Configuration directory: nuvora
- Configuration file: nuvora.yaml

Use a configurable reverse-domain application identifier until
domain ownership and production bundle identifiers are confirmed.

## Branding Requirements

Use Nuvora consistently across:

- Application interfaces
- Source code
- Package names
- Documentation
- API documentation
- Docker configuration
- Installation instructions
- Error messages
- Loading screens
- Administration dashboard
- Build artifacts
- Release packages

Do not use placeholder application names or branding from/inspired
applications in the finished product.

The entire Nuvora ecosystem should feel like one cohesive, premium
product family.

# PROJECT OVERVIEW

You are a senior software architect, full-stack developer, UI/UX designer,
media playback engineer, and performance optimization specialist.

Build a complete, production-ready, cross-platform media streaming
application with a self-hostable synchronization and administration server.

Take inspiration from:

- Stremio — content discovery, catalogs, addons and streaming
- Nuvio — modern aesthetics, customization and usability
- Jellyfin — self-hosting, media libraries and user management
- TiviMate — Live TV, IPTV management, EPG and remote navigation

Create an original application with its own identity, design system,
architecture and implementation.

The application should feel premium, fast, responsive, intuitive and highly
customizable across every supported platform.

The application must support both standalone usage and server-connected usage.

# 1. DEVELOPMENT REQUIREMENTS

Before implementing:

1. Inspect the existing repository and development environment.
2. Research current stable frameworks, libraries and platform limitations
   using official documentation.
3. Evaluate the best architecture for the entire application.
4. Create an implementation roadmap with milestones and acceptance criteria.
5. Document architectural decisions.
6. Establish the project structure.
7. Begin implementation immediately after planning.

Do not stop after creating a plan, frontend prototype or project scaffold.

Implement actual working functionality, persistent storage, integrations,
media playback, synchronization and administration.

Work autonomously through the development roadmap.

Maintain the following files throughout development:

- README.md
- ARCHITECTURE.md
- ROADMAP.md
- PROGRESS.md
- CHANGELOG.md
- AGENTS.md
- CONTRIBUTING.md
- SECURITY.md
- docs/

Keep these documents updated so future Codex sessions can continue
development without losing context.

At the beginning of every new session, read the project documentation,
inspect the current implementation and continue from the latest milestone.

# 2. SUPPORTED PLATFORMS

The application must support:

Mobile:

- iPhone
- iPad
- Android phones
- Android tablets

Television:

- Apple TV / tvOS
- Android TV
- Google TV
- Amazon Fire TV / Fire OS

Desktop:

- Windows
- macOS
- Linux

Server:

- Linux
- Docker
- Docker Compose
- Windows and macOS where practical
- x86_64 and ARM64

Provide a responsive web-based administration dashboard.

Every platform must have an interface optimized for its input methods,
screen size, viewing distance and operating system conventions.

Support:

- Touch
- Mouse
- Keyboard
- Television remotes
- D-pad navigation
- Game controllers
- Platform-specific back navigation
- Keyboard shortcuts
- Accessibility controls

Do not simply stretch a mobile interface onto a television.

# 3. TECHNICAL ARCHITECTURE

Prioritize performance, maintainability, reliability, portability,
resource efficiency and long-term scalability.

Recommended starting architecture:

- Shared core written in Rust or Kotlin Multiplatform
- SwiftUI for Apple platforms where appropriate
- Jetpack Compose and Compose for TV for Android platforms
- A suitable cross-platform desktop UI framework
- Native or well-supported platform-specific playback engines
- Rust or Go backend
- SQLite for local application storage
- PostgreSQL for server storage
- React and TypeScript for the administration dashboard
- REST API with OpenAPI documentation
- WebSockets for real-time updates
- Docker for deployment

Evaluate these recommendations before committing to them. Select the most
appropriate stack based on verified platform support and technical merit.

Avoid unnecessary duplication across platforms.

Share as much business logic as practical, including:

- Data models
- Network clients
- Authentication
- Playlist parsing
- Metadata processing
- Search
- Synchronization
- Addon integrations
- Provider integrations
- Caching
- Settings
- Playback state
- Content filtering
- Library management

Keep platform-specific functionality behind clearly defined interfaces.

Use a modular monorepo with a structure similar to:

/apps
/android
/apple
/desktop
/admin-web
/server
/core
/packages
/api
/database
/playback
/providers
/addons
/iptv
/metadata
/sync
/design-system
/infrastructure
/tests
/docs

Adapt the structure to the chosen technology stack.

# 4. UI AND UX DESIGN

Create a premium, cinematic and modern media application.

Design principles:

- Clean and minimal
- Content-first
- Consistent spacing
- Beautiful typography
- High-quality artwork
- Subtle gradients
- Smooth transitions
- Responsive interactions
- Clear visual hierarchy
- Excellent readability
- Minimal visual clutter
- Consistent design language across platforms

Use an original visual identity.

Default appearance:

- Dark charcoal or near-black backgrounds
- User-configurable accent color
- Large cinematic backdrop images
- Rounded media artwork
- Subtle shadows
- Carefully designed focus states
- Smooth horizontal scrolling
- Animated navigation
- Skeleton loading placeholders
- Optional transparency and blur effects
- OLED-friendly theme

Avoid excessive gradients, unnecessary borders, oversized controls,
generic dashboard layouts and distracting animations.

Create a reusable design system containing:

- Colors
- Typography
- Spacing
- Icons
- Buttons
- Cards
- Dialogs
- Navigation
- Input fields
- Loading indicators
- Focus indicators
- Animation timings
- Responsive breakpoints

Support light mode, dark mode, OLED mode and custom themes.

Respect platform accessibility settings and reduced motion preferences.

# 5. APPLICATION NAVIGATION

Provide the following primary sections:

- Home
- Discover
- Movies
- TV Shows
- Live TV
- TV Guide
- Search
- Library
- Favorites
- Downloads where supported
- Settings

Allow users to:

- Reorder navigation items
- Hide unused sections
- Select their default startup page
- Configure navigation position
- Customize available shortcuts

Mobile should support bottom navigation.

Desktop should support collapsible sidebar navigation.

Television should support remote-friendly sidebar navigation with
predictable focus movement and fast section switching.

# 6. HOME SCREEN

Create a fully customizable home screen.

Available sections should include:

- Featured content
- Continue watching
- Next episodes
- Recently watched
- Recently added
- Trending movies
- Trending TV shows
- Popular movies
- Popular TV shows
- Recommended content
- Watchlist
- Favorites
- Recently added IPTV VOD
- Favorite channels
- Recently watched channels
- Currently airing
- Upcoming programs
- Custom addon catalogs
- Media server libraries
- Custom collections

Users must be able to:

- Enable and disable sections
- Reorder sections
- Rename sections
- Change artwork style
- Select poster or landscape layouts
- Change row sizes
- Configure the number of visible items
- Select sources for each section
- Create custom sections
- Configure sorting and filtering
- Enable or disable the featured hero banner

Support automatic merging and deduplication of content from multiple
sources while preserving access to individual providers.

# 7. CONTENT DISCOVERY

Create advanced browsing and discovery functionality.

Support filtering and sorting by:

- Genre
- Release year
- Rating
- Language
- Country
- Runtime
- Resolution
- HDR format
- Provider
- Library
- Date added
- Popularity
- Watch status
- Availability
- Content type

Include:

- Infinite scrolling with efficient pagination
- Advanced search
- Search suggestions
- Search history
- Fuzzy matching
- Global search across all configured sources
- Voice search where supported
- Related content
- Cast and crew pages
- Collections
- Franchises
- Personalized recommendations
- Upcoming releases
- Release calendar

# 8. MOVIE AND TV SHOW DETAILS

Create beautiful cinematic detail pages containing:

- Backdrop artwork
- Posters
- Clear logos
- Title
- Original title
- Description
- Release date
- Runtime
- Genres
- Ratings
- Age classification
- Cast and crew
- Trailers
- Available sources
- Audio information
- Subtitle information
- Video quality
- HDR information
- Similar content
- Recommendations

For TV shows include:

- Season selection
- Episode lists
- Episode artwork
- Episode descriptions
- Watched indicators
- Playback progress
- Next episode
- Specials
- Upcoming episodes
- Season-level watched controls

Available actions:

- Play
- Resume
- Play from beginning
- Select source
- Add to library
- Add to favorites
- Add to watchlist
- Mark watched
- Mark unwatched
- Download where permitted
- View available versions

Provide optional spoiler protection that hides unwatched episode
descriptions and thumbnails.

# 9. MEDIA SOURCES AND PROVIDERS

Create a modular provider system.

Every provider should implement a common interface for supported
capabilities, including:

- Authentication
- Catalogs
- Search
- Metadata
- Libraries
- Content availability
- Stream resolution
- Subtitles
- Playback progress
- Watch history
- Health checks

Support multiple simultaneous providers and multiple accounts per provider.

Allow providers to be enabled, disabled, reordered and prioritized.

## Media Servers

Implement integrations for:

- Jellyfin
- Plex
- Emby
- Local media
- SMB network shares
- WebDAV
- Other compatible media servers through extensions

Support:

- Server discovery where available
- Authentication
- Library browsing
- Direct play
- Direct streaming
- Server-provided transcoding
- Multiple libraries
- Multiple server connections
- Playback progress synchronization
- User-specific library access
- Metadata retrieval
- Available audio and subtitle tracks

## Debrid Services

Implement modular integrations for:

- Real-Debrid
- AllDebrid
- Premiumize
- TorBox
- Additional services through the provider interface

Use documented provider APIs and supported authentication methods.

Support capabilities available through each provider, including:

- Account linking
- Account status
- Subscription expiration
- Cloud library browsing
- Authorized stream resolution
- Availability checks where supported
- Source selection
- Provider prioritization
- Connection testing
- Error handling
- Rate limiting

Support VOD and live sources where available through the provider.

Do not assume every provider supports identical functionality.

Only access media the user is authorized to access.

# 10. ADDON AND PLUGIN SYSTEM

Implement an addon system compatible with the documented Stremio addon
protocol and compatible addons used by Nuvio.

Research and verify actual protocol compatibility.

Support:

- Addon manifest URLs
- Addon installation from URLs
- Addon configuration
- Addon configuration URLs
- Catalog resources
- Metadata resources
- Stream resources
- Subtitle resources
- Supported resource extensions
- Content types
- ID prefixes
- Catalog filtering
- Pagination
- Addon ordering
- Addon updates
- Addon removal
- Addon health checks

Support multiple addons simultaneously.

Create an addon management screen containing:

- Name
- Logo
- Description
- Version
- Author
- Supported capabilities
- Connection status
- Configuration
- Last successful request
- Enable and disable controls
- Reordering
- Removal

Allow administrators to:

- Install global addons
- Enforce mandatory addons
- Disable specific addons
- Define permitted addons
- Restrict user-installed addons
- Configure addon priorities

Create a documented extension architecture for future custom providers
and plugins.

Treat remote addon responses as untrusted data.

Avoid executing arbitrary addon code on client devices.

Implement request timeouts, response validation, rate limiting, isolation
and appropriate network protections.

Respect platform distribution restrictions.

# 11. IPTV AND LIVE TV

Build a comprehensive Live TV experience inspired by TiviMate.

## Playlist Support

Support:

- M3U
- M3U8
- Extended M3U
- Xtream Codes compatible APIs
- Stalker / MAG portal compatible services
- XMLTV
- Gzip-compressed XMLTV
- Local playlist files
- Remote playlist URLs
- Multiple playlists
- Multiple EPG sources

Use authorized credentials and supported provider authentication.

Do not bypass subscription requirements, device authorization or access
controls.

Import all supported content types:

- Live TV channels
- Movies
- TV series
- Seasons
- Episodes
- Radio channels
- Catch-up content

Automatically classify content where possible.

Preserve original provider identifiers, categories, metadata and source
information.

## Playlist Management

Allow users and administrators to:

- Add playlists
- Edit playlists
- Remove playlists
- Rename playlists
- Reorder playlists
- Enable and disable playlists
- Configure automatic refresh
- Manually refresh playlists
- Test connections
- View import statistics
- Configure provider-specific settings
- Manage EPG sources
- View synchronization status

Support partial import failure without losing previously valid data.

## Channel Management

Implement:

- Favorites
- Custom channel groups
- Channel reordering
- Channel renaming
- Custom channel numbers
- Custom channel logos
- Hidden channels
- Hidden groups
- Channel filtering
- Channel search
- Recently watched channels
- Channel history
- Duplicate detection
- Playlist merging
- Custom channel mapping
- Parental controls
- Group-level restrictions

Preserve user customizations after playlist refreshes.

## Electronic Program Guide

Create a high-performance television guide featuring:

- Horizontal timeline
- Vertical channel list
- Current time indicator
- Current and upcoming programs
- Program information
- Program artwork where available
- Multiple days of guide data
- Searchable programs
- Program reminders
- Catch-up indicators
- Favorite channel filtering
- Channel group filtering
- Automatic EPG matching
- Manual EPG assignment
- Configurable time offsets
- Multiple EPG sources
- Missing EPG indicators

Support smooth horizontal and vertical navigation using television remotes.

Virtualize both axes of the EPG grid.

## Live TV Playback

Implement:

- Fast channel switching
- Previous channel shortcut
- Channel up and down
- Numeric channel selection where supported
- Mini guide
- Quick channel list
- Picture-in-picture
- Multiview where supported
- Configurable buffering
- Automatic reconnection
- Alternative stream fallback
- Catch-up TV
- Timeshift where supported
- Recording where supported and authorized
- Scheduled recordings where supported
- Audio track selection
- Subtitle selection
- Channel information overlay
- Current and next program display

Respect provider connection limits.

# 12. LARGE PLAYLIST PERFORMANCE

Large playlist performance is a critical project requirement.

Design and benchmark the application against datasets containing:

- 100,000+ live channels
- 500,000+ movies
- 100,000+ TV series
- Millions of episodes
- Millions of EPG entries
- Multiple simultaneous playlists

The application must remain usable during imports and refreshes.

Implement:

- Streaming parsers
- Incremental database writes
- Batched transactions
- Database indexes
- Full-text search
- Lazy loading
- Cursor-based pagination
- Virtualized lists and grids
- Background processing
- Incremental synchronization
- Differential updates where possible
- Content hashing
- Efficient duplicate detection
- Bounded memory usage
- Cancellation support
- Resumable imports where practical
- Progress reporting
- Prioritized loading
- Configurable cache limits
- Database maintenance
- Automated expiration of obsolete EPG entries

Never load an entire large playlist or EPG dataset into application memory
when streaming processing is available.

Avoid reparsing unchanged sources.

Keep the UI thread free of intensive parsing, database operations,
network processing and image decoding.

# 13. UNIFIED MEDIA LIBRARY

Create a unified library that combines content from:

- IPTV VOD
- Debrid providers
- Media servers
- Addons
- Local media
- Network shares

Deduplicate content using reliable identifiers such as:

- TMDB IDs
- IMDb IDs
- TVDB IDs
- Provider-specific identifiers
- Normalized titles
- Release years
- Season and episode numbers

Keep provider records separate from canonical media records.

Allow a single movie or episode to contain multiple playable sources.

Display all available versions, including:

- Resolution
- File size
- Source
- Provider
- Video codec
- Audio codec
- HDR format
- Language
- Subtitles
- Bitrate when available

Allow manual correction of incorrect metadata matches.

Provide automatic source selection based on configurable preferences.

# 14. METADATA SYSTEM

Implement configurable metadata providers for:

- TMDB
- TVDB
- IMDb data through authorized APIs
- Fanart.tv
- Media server metadata
- Playlist metadata
- Addon metadata

Support:

- Multiple metadata languages
- Regional preferences
- Artwork selection
- Poster selection
- Background artwork
- Clear logos
- Cast and crew
- Ratings
- Genres
- Descriptions
- Trailers
- Episode information
- Manual metadata matching
- Metadata refresh
- Metadata caching
- Provider priority
- Metadata fallback

Respect provider licensing, attribution requirements and API rate limits.

Load metadata on demand and prioritize content currently visible to the user.

# 15. MEDIA PLAYER

Build a high-quality, feature-rich media player.

Evaluate playback engines such as:

- AVPlayer
- Android Media3 / ExoPlayer
- libmpv
- VLC
- FFmpeg-based solutions where appropriate

Select the best supported engine for each platform.

Maintain a shared playback interface and consistent user experience.

Support, subject to hardware, platform and licensing availability:

Video:

- H.264
- H.265 / HEVC
- AV1
- VP9
- MPEG-2
- HDR10
- HDR10+
- Dolby Vision
- Hardware acceleration

Containers and protocols:

- MKV
- MP4
- AVI
- MPEG-TS
- HLS
- MPEG-DASH
- HTTP and HTTPS streams
- Local media
- Supported network protocols

Audio:

- AAC
- AC3
- E-AC3
- DTS
- TrueHD
- FLAC
- Dolby Atmos
- Audio passthrough where supported

Subtitles:

- SRT
- ASS
- SSA
- WebVTT
- Embedded subtitles
- External subtitles
- Subtitle provider integrations

Player features:

- Resume playback
- Playback speed
- Seek controls
- Double-tap seeking
- Configurable skip intervals
- Chapter navigation
- Skip intro
- Skip credits
- Automatic next episode
- Audio delay
- Subtitle delay
- Subtitle customization
- Preferred audio language
- Preferred subtitle language
- Forced subtitle preferences
- Aspect ratio selection
- Zoom and crop
- Frame rate matching
- Refresh rate matching
- Resolution matching
- Picture-in-picture
- Background audio
- Playback statistics
- Network statistics
- Buffer information
- Codec information
- Source switching
- Automatic stream recovery
- External player support where permitted

Detect device capabilities and provide graceful fallback behavior.

Never claim support for a codec or feature that has not been validated
on the target platform.

# 16. ACCOUNTS AND USER MANAGEMENT

Support two operating modes.

## Standalone Mode

Users can use the application without connecting to a server.

Standalone mode supports:

- Local profiles
- Local settings
- Local providers
- Local playlists
- Local addons
- Local library
- Local watch history
- Local playback progress
- Settings import
- Settings export
- Local backups

No server or internet account should be required for standalone operation.

## Server-Connected Mode

Users connect to a self-hosted server using:

- Server URL
- Username and password
- QR code pairing
- Device pairing code

Support multiple user accounts with exactly one primary administrator.

The administrator can:

- Create users
- Edit users
- Disable users
- Delete users
- Reset passwords
- Manage profiles
- Manage connected devices
- Revoke active sessions
- Set account permissions
- Assign libraries
- Assign providers
- Assign playlists
- Assign addons
- Configure global settings
- Configure individual user settings
- Override user settings
- Lock individual settings
- Manage parental controls
- Configure device limits
- Configure concurrent playback limits
- Import settings
- Export settings
- Create backups
- Restore backups
- View administrative audit logs

Provide a secure process for administrator recovery and ownership transfer.

Regular users can:

- Manage their own permitted preferences
- Manage their watchlist
- Manage favorites
- Manage playback settings
- Customize their interface
- Manage permitted providers
- Manage permitted playlists
- Manage permitted addons
- Manage their connected devices
- View their own watch history

Regular users must never gain administrative permissions through client-side
changes or direct API requests.

Enforce all permissions on the server.

# 17. SETTINGS AND ADMINISTRATIVE OVERRIDES

Implement a centralized, schema-driven settings system.

Every setting should support applicable scopes:

- Application default
- Server global default
- Group default
- User preference
- Device preference
- Administrator-enforced value

Use a documented precedence model.

Administrator-enforced values always take priority.

Administrators must be able to:

- Set a global default for all users
- Apply settings to selected users
- Override individual settings
- Lock individual settings
- Lock entire categories
- Allow users to customize specific settings
- Reset users to server defaults
- Copy settings between users
- Create reusable settings templates
- Apply settings immediately to connected devices

Users should see when a setting is managed by their administrator.

Locked settings must display a lock icon and explanatory text.

Settings categories should include:

- General
- Appearance
- Home screen
- Navigation
- Playback
- Audio
- Subtitles
- Live TV
- TV Guide
- Playlists
- Providers
- Addons
- Metadata
- Libraries
- Synchronization
- Notifications
- Parental controls
- Accessibility
- Performance
- Network
- Storage
- Privacy
- Advanced

Generate settings interfaces from shared schemas where practical.

# 18. IMPORT AND EXPORT RULES

These rules are mandatory.

## Standalone Mode

A standalone user may:

- Import settings
- Export settings
- Create backups
- Restore backups
- Transfer local configuration between devices

## Server-Connected Mode

Only the administrator may:

- Import settings
- Export settings
- Import server configuration
- Export server configuration
- Export individual user configurations
- Restore configuration backups
- Migrate configuration between servers

Regular server-connected users must not be able to access configuration
import or export functionality.

Enforce this restriction in both the user interface and backend API.

Being temporarily offline must not convert a server-managed account into
an unrestricted standalone account.

Keep standalone and server-managed data isolated.

Prevent server-managed credentials and restricted configuration from
being exported by disconnecting from a server.

## Backup Format

Use a versioned, documented and portable backup format.

Support:

- Selective backup
- Full backup
- Settings-only backup
- Playlist configuration
- Addon configuration
- Provider configuration
- User preferences
- Library data
- Watch history
- Favorites
- Customizations

Exclude secrets by default.

When secrets must be included, use authenticated encryption with secure
key handling.

Validate all imported files.

Provide an import preview, conflict resolution, schema migration and
transactional rollback if an import fails.

# 19. SELF-HOSTED SERVER

Build a lightweight, efficient, self-hostable server.

The server should be responsible for:

- Authentication
- User management
- Permissions
- Settings management
- Administrative overrides
- Device management
- Synchronization
- Playlist management
- EPG processing
- Metadata caching
- Provider management
- Addon management
- Library synchronization
- Playback history
- Playback progress
- Watchlists
- Favorites
- Background jobs
- Backup and restore
- Audit logging

Deployment requirements:

- Docker image
- Docker Compose configuration
- Persistent volumes
- Environment variable configuration
- PostgreSQL support
- Automated database migrations
- Health checks
- Graceful shutdown
- Automatic restart support
- ARM64 support
- x86_64 support
- Reverse proxy support
- HTTPS compatibility
- Configurable ports
- Structured logging
- Backup documentation
- Upgrade documentation

The server should run efficiently on a NAS, Raspberry Pi, mini PC,
home server or VPS, with documented resource recommendations for
different library sizes.

Avoid requiring server-side video transcoding for normal synchronization
and direct playback.

Provide a clear first-run setup wizard for creating the administrator
account and configuring the server.

# 20. WEB ADMINISTRATION DASHBOARD

Build a polished, responsive administration dashboard.

Include:

## Overview

- Server status
- Connected users
- Active devices
- Active playback sessions
- CPU usage
- Memory usage
- Storage usage
- Database size
- Playlist statistics
- EPG status
- Provider health
- Recent activity
- Background job status

## Management

- Users
- Permissions
- Devices
- Libraries
- Playlists
- Channels
- Channel groups
- EPG sources
- Providers
- Addons
- Metadata
- Global settings
- User settings
- Settings templates
- Backups
- Scheduled tasks
- Logs
- System configuration
- Updates

Provide bulk actions, filtering, sorting, search, pagination and
confirmation dialogs for destructive operations.

Make complex configuration understandable to non-technical administrators.

# 21. SYNCHRONIZATION

Implement reliable synchronization between devices.

Synchronize:

- Playback position
- Watched status
- Watch history
- Continue watching
- Watchlist
- Favorites
- Library
- User settings
- Home screen configuration
- Themes
- Navigation
- Providers
- Addons
- Playlists
- Channel organization
- Channel favorites
- EPG preferences
- Parental controls

Support:

- Real-time updates
- Incremental synchronization
- Offline operation
- Local caching
- Retry queues
- Conflict resolution
- Versioned records
- Deletion tracking
- Transactional updates
- Device-specific preferences
- Reconnection recovery
- Idempotent requests

Prevent outdated devices from overwriting newer playback progress.

Distinguish intentional rewatches and manual progress resets from stale
synchronization updates.

Administrator-enforced settings must remain effective during offline usage.

Allow users to start watching on one device and continue on another.

# 22. CUSTOMIZATION

Customization is a major selling point.

Provide extensive customization without overwhelming new users.

Support basic and advanced settings views.

## Appearance

- Custom themes
- Accent colors
- Background colors
- Background images
- OLED mode
- Font selection
- Font size
- UI scaling
- Corner radius
- Transparency
- Blur intensity
- Animation speed
- Animation disabling
- Poster size
- Card spacing
- Grid density
- Poster aspect ratio
- Landscape artwork
- Clear logos
- Rating badges
- Quality badges
- Watched indicators
- Progress bars

## Navigation

- Sidebar position
- Navigation order
- Hidden sections
- Startup page
- Custom shortcuts
- Remote button mappings
- Long-press actions
- Back button behavior

## Playback

- Default player
- Source priority
- Preferred resolution
- Maximum bitrate
- Preferred codecs
- HDR preferences
- Audio preferences
- Subtitle preferences
- Automatic playback
- Autoplay next episode
- Buffer settings
- Hardware acceleration
- External player preferences

## Live TV

- Guide layout
- Channel row height
- Timeline scale
- Channel logos
- Channel numbers
- Program colors
- Guide transparency
- Preview window
- Default channel group
- Startup channel
- Last channel behavior
- Channel switching behavior

Provide reset-to-default functionality for each settings category.

# 23. TELEVISION EXPERIENCE

Television usability is a first-class priority.

Optimize for Apple TV, Android TV and Fire TV.

Requirements:

- Complete D-pad navigation
- Predictable focus behavior
- Persistent focus memory
- Smooth directional navigation
- Visible focus indicators
- No inaccessible controls
- No focus traps
- Remote-friendly text entry
- Fast back navigation
- Long-press menus
- Context menus
- Configurable remote shortcuts
- Large readable typography
- Ten-foot interface design
- Fast application startup
- Smooth scrolling
- Efficient memory usage
- Low-end hardware support

Every screen must be usable without touch input or a mouse.

Restore the previous scroll position and selected item when navigating back.

# 24. PERFORMANCE AND OPTIMIZATION

Performance is a core feature.

Establish measurable performance budgets and benchmark throughout development.

Initial targets on representative supported hardware:

- Smooth 60 FPS navigation where hardware permits
- Cold startup under 2 seconds on modern hardware
- Warm startup under 500 milliseconds
- Local search results within 100 milliseconds
- Near-instant cached screen transitions
- Low idle CPU usage
- Bounded memory consumption
- Minimal battery consumption
- Minimal unnecessary network requests
- Fast playback startup
- Fast channel switching

Treat these as engineering targets and report measured results honestly.

Implement:

- Asynchronous operations
- Background workers
- Lazy initialization
- Image caching
- Image resizing
- Image prefetching
- Request deduplication
- Connection pooling
- HTTP caching
- Efficient database queries
- Query profiling
- Indexed search
- Pagination
- View recycling
- Memory pressure handling
- Adaptive cache management
- Cancellation of obsolete requests
- Exponential retry backoff
- Resource-aware concurrency
- Incremental rendering

Provide configurable performance profiles:

- Automatic
- Low memory
- Balanced
- High performance

Test specifically on lower-powered Fire TV and Android TV devices.

# 25. SECURITY AND PRIVACY

Implement security from the beginning.

Requirements:

- Secure password hashing using Argon2id
- Secure session management
- Rotating refresh tokens
- Session revocation
- Role-based access control
- Optional two-factor authentication
- Login rate limiting
- Brute-force protection
- Secure device pairing
- Encrypted credential storage
- Platform secure storage
- Keychain and Keystore integration
- TLS support
- Input validation
- Safe database queries
- Secure backup encryption
- Secret redaction in logs
- Protection against malicious playlist content
- Protection against malicious addon responses
- Appropriate SSRF protections for server-side requests
- Dependency auditing
- Administrative audit logs

Protect provider credentials from unauthorized users.

Where possible, use scoped temporary playback authorization instead of
exposing shared provider credentials.

Document unavoidable credential exposure associated with direct playback.

Do not include advertising, tracking or mandatory telemetry.

Keep user data under the user's control.

Use optional, explicitly enabled diagnostic reporting.

# 26. ERROR HANDLING

Provide meaningful, user-friendly error messages for:

- Server unavailable
- Authentication failure
- Invalid playlist
- Expired subscription
- Provider unavailable
- Addon timeout
- Missing metadata
- Unsupported codec
- Playback failure
- Network disconnection
- Insufficient storage
- Synchronization conflicts
- Database errors
- Import failures

Implement graceful degradation.

The failure of one provider, playlist or addon must not prevent the rest
of the application from functioning.

Provide retry actions, diagnostic information and sanitized log export.

# 27. TESTING AND QUALITY

Create automated tests for:

- Playlist parsing
- Xtream integration
- Stalker integration
- EPG parsing
- Metadata matching
- Content deduplication
- Provider integrations
- Addon compatibility
- Authentication
- Permissions
- Administrative overrides
- Import and export restrictions
- Offline behavior
- Synchronization
- Conflict resolution
- Playback progress
- Database migrations
- Caching
- Search
- Large datasets
- API endpoints
- Navigation
- Remote focus behavior

Include:

- Unit tests
- Integration tests
- End-to-end tests
- UI tests
- Performance benchmarks
- Memory profiling
- Load testing
- Security tests
- Regression tests

Generate synthetic test datasets containing hundreds of thousands of
media records and millions of EPG entries.

Use mock providers and authorized sample media during development.

Set up continuous integration for supported build environments.

Run formatting, linting, type checking, builds and tests after significant
changes.

Fix failures before marking milestones complete.

Clearly distinguish tested functionality from functionality awaiting
hardware, credentials or platform-specific verification.

# 28. DEVELOPMENT ROADMAP

Implement the application in the following phases.

Each phase must produce working, testable functionality.

## Phase 1 — Foundation

- Architecture
- Technology selection
- Monorepo
- Shared core
- Database
- API contracts
- Design system
- Build infrastructure
- CI/CD
- Initial platform applications
- Basic media playback proof of concept

## Phase 2 — Server and Accounts

- Self-hosted server
- Docker deployment
- Authentication
- Administrator account
- User management
- Device pairing
- Settings system
- Administrative overrides
- Web administration dashboard

## Phase 3 — Application Interface

- Navigation
- Home screen
- Discover
- Library
- Search
- Settings
- Movie details
- TV show details
- Responsive layouts
- Television navigation

## Phase 4 — IPTV

- M3U parsing
- Xtream Codes integration
- Stalker integration
- Live channels
- IPTV movies
- IPTV TV series
- Playlist management
- Channel organization
- XMLTV
- EPG
- Live TV playback
- Large dataset optimization

## Phase 5 — Providers and Addons

- Stremio-compatible addons
- Addon management
- Jellyfin
- Plex
- Emby
- Debrid integrations
- Local media
- Network shares
- Unified provider system

## Phase 6 — Unified Library

- Metadata providers
- Deduplication
- Source aggregation
- Source selection
- Advanced search
- Recommendations
- Collections
- Watchlists
- Favorites

## Phase 7 — Advanced Playback

- Platform-specific playback engines
- Audio settings
- Subtitle management
- HDR
- Hardware acceleration
- Frame rate matching
- Automatic next episode
- Skip intro
- Playback recovery
- Picture-in-picture
- Multiview
- Catch-up and recording

## Phase 8 — Synchronization

- Cross-device playback progress
- Real-time synchronization
- Offline support
- Settings synchronization
- Conflict resolution
- Import and export
- Backups
- Restore functionality

## Phase 9 — Customization

- Advanced theming
- Home screen editor
- Navigation editor
- Custom layouts
- Remote control mapping
- Settings templates
- Device-specific preferences

## Phase 10 — Production Readiness

- Performance optimization
- Security review
- Accessibility
- Localization
- Automated testing
- Hardware testing
- Packaging
- Installers
- Deployment
- Documentation
- Release preparation

# 29. DEFINITION OF DONE

A feature is complete only when:

- It has a functional implementation.
- It is connected to real application data.
- Its data persists correctly.
- Permissions are enforced.
- Loading states are implemented.
- Empty states are implemented.
- Error states are implemented.
- Relevant tests pass.
- Performance has been considered.
- Platform limitations are documented.
- Documentation is updated.

Do not mark features complete when they consist only of:

- Placeholder screens
- Non-functional buttons
- Hardcoded sample data
- Empty provider implementations
- Unconnected settings
- Mock API responses
- Unverified integrations

Mock data is acceptable for automated tests, development previews and
demonstrations when clearly identified.

# 30. DELIVERABLES

The completed repository must contain:

- Complete source code
- All supported client applications
- Shared application core
- Self-hosted backend
- Web administration dashboard
- Database migrations
- Dockerfiles
- Docker Compose configuration
- Environment configuration examples
- Automated tests
- Performance benchmarks
- Build scripts
- Packaging scripts
- Installation instructions
- Deployment instructions
- Development documentation
- API documentation
- Provider documentation
- Addon development documentation
- Backup and restore documentation
- Troubleshooting documentation
- Platform feature compatibility matrix
- Third-party license information

Provide reproducible build instructions for every platform.

Document external requirements such as Apple signing certificates,
developer accounts, physical test devices and provider credentials.

# 31. EXECUTION INSTRUCTIONS

Start working on the project now.

Make practical engineering decisions independently.

Prefer mature, actively maintained and appropriately licensed dependencies.

Avoid unnecessary complexity and premature optimization while designing
for large-scale media libraries from the beginning.

Prioritize a working end-to-end implementation before expanding secondary
features.

Create a vertical slice early that demonstrates:

1. Starting the self-hosted server.
2. Creating an administrator.
3. Creating a regular user.
4. Connecting a client.
5. Importing an authorized M3U playlist.
6. Browsing live channels and VOD.
7. Playing media.
8. Saving playback progress.
9. Synchronizing progress to another client.
10. Enforcing an administrator-controlled setting.

Continue implementing the remaining roadmap after the vertical slice works.

Do not repeatedly ask for confirmation between phases.

If a task is blocked by platform tooling, external credentials or unavailable
hardware, document the blocker and continue with other available work.

Never fabricate successful builds, integrations, tests or benchmarks.

After every significant milestone:

- Run relevant tests.
- Run relevant builds.
- Fix identified issues.
- Update PROGRESS.md.
- Update ROADMAP.md.
- Document remaining work.
- Continue to the next milestone.

If a session ends before the application is complete, leave the repository
in a working state with precise continuation instructions.

The final goal is a polished, reliable, highly customizable, self-hostable
media application that can serve as a unified destination for movies,
TV shows, personal media libraries and Live TV across all supported devices.

Begin implementation immediately.
