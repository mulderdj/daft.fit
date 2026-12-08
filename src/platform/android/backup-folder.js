// @ts-check
//
// The BackupFolder plugin (android/.../BackupFolderPlugin.java): the folder the
// rider picked for backups. Used by src/backup/app.js, loaded only on Android.
//
import { registerPlugin } from '@capacitor/core';

const nativeBackupFolder = registerPlugin('BackupFolder');

export { nativeBackupFolder };
