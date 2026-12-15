// Read-only proof for the Mongo fixture (counts and permission results only; never prints credentials).
const pw = process.env.LOCAL_MONGO_PASSWORD;
if (!pw) throw new Error('LOCAL_MONGO_PASSWORD is not set');
const root = db.getSiblingDB('admin');
root.auth('darp_root', pw);
const s = db.getSiblingDB('LTHS-IPD-CLINICAL').api_audit_log;
const pct = (n, d) => (100 * n / d).toFixed(1) + '%';
const total = s.countDocuments({});
const withBiz = s.countDocuments({ customerBusinessId: { $exists: true } });
print('docs=' + total);
print('missingSiteId=' + pct(s.countDocuments({ siteId: { $exists: false } }), total));
print('missingCustomerOrBusiness=' + pct(s.countDocuments({ $or: [{ customerId: { $exists: false } }, { customerBusinessId: { $exists: false } }] }), total));
print('customerBusinessId int=' + pct(s.countDocuments({ customerBusinessId: { $type: 'int' } }), withBiz) + ' long=' + pct(s.countDocuments({ customerBusinessId: { $type: 'long' } }), withBiz));
print('responseBody present=' + pct(s.countDocuments({ responseBody: { $exists: true } }), total));
print('docs over 900KB=' + s.countDocuments({ $expr: { $gt: [{ $bsonSize: '$$ROOT' }, 900000] } }) + ' over 14MB=' + s.countDocuments({ $expr: { $gt: [{ $bsonSize: '$$ROOT' }, 14000000] } }));
const dst = db.getSiblingDB('LTHS-IPD-CLINICAL-RESTORE').api_audit_log;
print('indexes source=' + s.getIndexes().length + ' restore=' + dst.getIndexes().length + ' restoreDocs=' + dst.countDocuments({}));
print('collections in source db=' + db.getSiblingDB('LTHS-IPD-CLINICAL').getCollectionNames().join(','));

const uri = 'mongodb://127.0.0.1:57017/admin?replicaSet=rs0';
const reader = connect(uri);
reader.auth('darp_reader', pw);
try { reader.getSiblingDB('LTHS-IPD-CLINICAL').api_audit_log.insertOne({ probe: 1 }); print('FAIL reader insert allowed'); }
catch (e) { print('PASS reader insert denied (' + e.codeName + ')'); }
const restorer = connect(uri);
restorer.auth('darp_restorer', pw);
const r = restorer.getSiblingDB('LTHS-IPD-CLINICAL-RESTORE').api_audit_log;
print('restorer insert into restore db acknowledged=' + r.insertOne({ probe: 1 }).acknowledged);
r.deleteOne({ probe: 1 });
try { restorer.getSiblingDB('LTHS-IPD-CLINICAL').api_audit_log.insertOne({ probe: 1 }); print('FAIL restorer wrote to source db'); }
catch (e) { print('PASS restorer insert into source db denied (' + e.codeName + ')'); }
