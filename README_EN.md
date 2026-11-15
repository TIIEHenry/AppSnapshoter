# AppSnapshoter

[中文](README.md) | English

A root-required Android app snapshot tool that quickly packages an app's APK, data directories, OBB, media files, etc. into **compressed snapshots** for backup and restore, with Syncthing sync support.

## Star History

<a href="https://www.star-history.com/?repos=TIIEHenry%2FAppSnapshoter&type=date&legend=top-left">

 <picture>
   <source media="(prefers-color-scheme: dark)" srcset="https://api.star-history.com/chart?repos=TIIEHenry/AppSnapshoter&type=date&theme=dark&legend=top-left" />
   <source media="(prefers-color-scheme: light)" srcset="https://api.star-history.com/chart?repos=TIIEHenry/AppSnapshoter&type=date&legend=top-left" />
   <img alt="Star History Chart" src="https://api.star-history.com/chart?repos=TIIEHenry/AppSnapshoter&type=date&legend=top-left" />
 </picture>
</a>

## Features

- **One-tap Archive / One-tap Restore**: Long-press an app to open its menu, tap the archive icon to create a snapshot, and tap an archive to restore it
- **Blazing Fast Snapshots**: Native JNI-based TAR packaging + ZSTD compression, far exceeding pure Java solutions
- **Smart APK Deduplication**: APKs shared across apps are not compressed repeatedly, saving storage and time
- **Multiple Archive Management**: Keep multiple historical archives per app, roll back to any version at any time
- **Custom Compression Items**: Beyond default directories, freely add extra directories for compression to meet different needs
- **Streaming Pipeline**: FIFO pipes and `ParcelFileDescriptor`-based streaming compression — no intermediate files, saving storage
- **Root Service Architecture**: AIDL + libsu root service IPC — UI layer never touches root kernel logic directly, safe and reliable
- **Group Management**: Group apps and perform batch snapshot/restore operations by group
- **Timeline View**: Browse snapshots across groups by time range; multi-select batch restore (newest/oldest strategy), delete, and export
- **Pure Native UI**: Built with ViewBinding + DataBinding, no Compose dependency, lightweight

## Screenshots

| Home | Snapshotting | Archive List |
|:---:|:---:|:---:|
| ![Home](docs/screenshots/home.png) | ![Snapshotting](docs/screenshots/snapshotting.png) | ![Archive List](docs/screenshots/archives.png) |

| App Config | Timeline | Apps |
|:---:|:---:|:---:|
| ![App Config](docs/screenshots/app-config.png) | ![Timeline](docs/screenshots/timeline.png) | ![Apps](docs/screenshots/apps.png) |

## Usage Guide

### Prerequisites

- Rooted Android device
- Minimum Android 9 (API 28)

### Upgrading from 1.3.0 or earlier

GitHub releases through 1.3.0 were each signed with a different debug key, so they cannot be upgraded in place. The first release signed with the fixed release key has to be installed after an uninstall. Uninstalling clears on-device MMKV state (the group registry, archive-tab order, custom group roots, external-service switches and allow lists, and similar settings). Snapshot files stay on shared storage.

### Basic Workflow

1. **Grant Permissions**: The app will request Root permission on first launch — please allow it
2. **Create Groups**: On the Archives tab, tap the folder icon (Add group) in the top bar and create at least one group (used to organize apps and archives)
3. **Add Apps**: On the Archives tab, add the apps you want to snapshot into a group
4. **Configure Snapshot** (optional): Long-press an app and tap the gear in the menu to open its config page. Choose directories to include (data, obb, media), add custom directories, and decide whether to include split APKs
5. **Create Snapshot**: Long-press an installed app and tap the archive icon in the menu. An app that is not installed cannot be snapshotted. Progress shows the current stage (preprocessing → packaging)
6. **View Archives**: Long-press an app. The menu lists that app's archive names. Tap one to see its backup time, size, and version. Each app can keep multiple archives
7. **Timeline**: Switch to the Timeline tab to filter snapshots by today, yesterday, 7 days, 30 days, or a custom range; multi-select for batch restore, delete, or export
8. **One-tap Restore**: Long-press an app and tap the target archive in the menu. Tapping an installed app's icon launches it

### Group Management

On the Archives tab, tap the folder icon (Add group) in the top bar to create a group or a group set and categorize apps for batch snapshot or restore. The settings icon at the top right opens ignored apps, the external service, and About.

### Syncthing Cross-device Sync

Pair with [Syncthing-Android](https://github.com/researchxxl/syncthing-android) to sync snapshot data and configuration across multiple devices.

**How it works**: All AppSnapshoter data is stored at:

| Content | Path |
|---------|------|
| Global config / App config / Snapshot archives (default) | `/storage/emulated/0/Android/snapshot/` |
| Per-group archive directory | Customizable `rootPath` in group settings |

**Steps**:

1. Install [Syncthing-Android](https://github.com/researchxxl/syncthing-android) on both devices
2. In Syncthing, add a shared folder with the path set to AppSnapshoter's global root directory `/storage/emulated/0/Android/snapshot/`
3. If certain groups use a custom `rootPath`, add the corresponding directory as a shared folder as well
4. Once sync is complete, the other device will have the same configuration and snapshot archives — just restore directly

**Note**: MMKV internal storage (`{filesDir}/mmkv/`) is in the app's private directory and is not within Syncthing's sync scope. Group lists and ordering are stored in MMKV — you'll need to manually recreate groups on a new device. Subsequent config changes will sync via JSON files.

## Credits

This project references the design of [Android-DataBackup](https://github.com/XayahSuSuSu/Android-DataBackup.git).

Special thanks to myself: this is my first project that incorporates a bit of VibeCoding, though most of it is still hand-written. It may not be the most elegant, but old-school coding has its own charm.

## Donate

If you find this project helpful, donations are welcome to support development. All donations will be used to purchase Claude API tokens to continuously improve and optimize app features.

| WeChat Pay | Alipay |
|:---:|:---:|
| ![WeChat Pay](docs/screenshots/weixin.png) | ![Alipay](docs/screenshots/alipay.jpg) |

## License

This project is licensed under the [GNU General Public License v3.0](LICENSE).
