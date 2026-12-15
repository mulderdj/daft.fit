// @ts-check
//
// The BackupFolder plugin (android/.../BackupFolderPlugin.java): the folder the
// rider picked for backups. Used by src/backup/app.js, loaded only on Android.
//
import { nativePlugin } from './plugins.js';

const nativeBackupFolder = nativePlugin('BackupFolder');

export { nativeBackupFolder };
