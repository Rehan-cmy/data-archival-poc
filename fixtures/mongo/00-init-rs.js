// Replica set rs0 with the member advertised as 127.0.0.1:57017 so the Windows host can reconnect after
// discovery (plan 4.4). Safe to re-run: only initiates when the node is not yet a replica set member.
if (!db.hello().setName) {
  rs.initiate({ _id: 'rs0', members: [{ _id: 0, host: '127.0.0.1:57017' }] });
  print('replica set initiated');
} else {
  print('replica set already initiated');
}
for (let i = 0; i < 60; i++) {
  if (db.hello().isWritablePrimary) break;
  sleep(1000);
}
if (!db.hello().isWritablePrimary) throw new Error('no primary after 60 s');
print('primary ready');
