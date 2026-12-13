// Demo-only canonical baseline: preserves the current verified owner's
// exact read/save/restore/delete behavior. Not an active Preview rules file.
function backupOwnerEnabled(uid) {
  return owner(uid)
    && request.auth.token.email_verified == true
    && get(/databases/$(database)/documents/config/privateBackup).data.enabled == true;
}
function canonicalBackupData(d) {
  return exact(d, ['schema', 'revision', 'payload', 'updatedAt'])
    && d.schema is int && d.schema == 1
    && d.revision is int && d.revision >= 1
    && d.payload is bytes && d.payload.size() > 0 && d.payload.size() <= 786432
    && d.updatedAt == request.time;
}
match /pointifyPrivateBackups/{uid}/snapshots/current {
  allow get: if backupOwnerEnabled(uid);
  allow list: if false;
  allow create: if backupOwnerEnabled(uid) && backupAccountCanWrite(uid)
    && canonicalBackupData(request.resource.data) && request.resource.data.revision == 1;
  allow update: if backupOwnerEnabled(uid) && backupAccountCanWrite(uid)
    && canonicalBackupData(request.resource.data)
    && request.resource.data.revision == resource.data.revision + 1;
  allow delete: if backupOwnerEnabled(uid) && backupAccountCanWrite(uid);
}
