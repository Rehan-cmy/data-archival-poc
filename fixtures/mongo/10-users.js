// Users (plan 5.5). The first user is created through the localhost exception (this script runs inside the
// container). Passwords come from the LOCAL_MONGO_PASSWORD environment variable and are never printed.
const pw = process.env.LOCAL_MONGO_PASSWORD;
if (!pw) throw new Error('LOCAL_MONGO_PASSWORD is not set');
const admin = db.getSiblingDB('admin');

let authed = false;
try { authed = admin.auth('darp_root', pw); } catch (e) { authed = false; }
if (!authed) {
  admin.createUser({ user: 'darp_root', pwd: pw, roles: [{ role: 'root', db: 'admin' }] });
  admin.auth('darp_root', pw);
  print('created darp_root');
}

function ensureUser(user, roles) {
  if (admin.getUser(user)) {
    admin.updateUser(user, { pwd: pw, roles: roles });
    print('updated ' + user);
  } else {
    admin.createUser({ user: user, pwd: pw, roles: roles });
    print('created ' + user);
  }
}
ensureUser('darp_reader', [{ role: 'read', db: 'LTHS-IPD-CLINICAL' }]);
ensureUser('darp_restorer', [{ role: 'readWrite', db: 'LTHS-IPD-CLINICAL-RESTORE' }]);
