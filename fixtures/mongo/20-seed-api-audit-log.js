// Seed for LTHS-IPD-CLINICAL.api_audit_log (plan 5.4): 100,000 synthetic documents, deterministic (seeded RNG).
// No real data. Idempotent through the darp_seed_marker collection.
const pw = process.env.LOCAL_MONGO_PASSWORD;
if (!pw) throw new Error('LOCAL_MONGO_PASSWORD is not set');
db.getSiblingDB('admin').auth('darp_root', pw);

const SRC = db.getSiblingDB('LTHS-IPD-CLINICAL');
const DST = db.getSiblingDB('LTHS-IPD-CLINICAL-RESTORE');
const TOTAL = 100000;

function indexes(database) {
  const c = database.getCollection('api_audit_log');
  c.createIndex({ timestamp: 1 });
  c.createIndex({ customerBusinessId: 1, timestamp: -1 });
  c.createIndex({ module: 1 });
  c.createIndex({ patientId: 1 });
}

// mulberry32: small seeded PRNG so every reset produces the same shape.
let state = 42;
const rand = () => {
  state |= 0; state = (state + 0x6D2B79F5) | 0;
  let t = Math.imul(state ^ (state >>> 15), 1 | state);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
};

// The marker lives in the admin database so no fixture bookkeeping sits inside the source database.
const MARKER = db.getSiblingDB('admin').getCollection('darp_seed_marker');
if (MARKER.countDocuments({ name: 'api_audit_log' }) > 0) {
  print('SKIP: api_audit_log already seeded');
} else {
  // A previous run may have been interrupted before the marker was written: start from an empty collection.
  SRC.getCollection('api_audit_log').drop();
  const pick = (a) => a[Math.floor(rand() * a.length)];
  const now = Date.now();
  const span = 730 * 24 * 3600 * 1000;
  const modules = ['ipd', 'billing', 'pharmacy', 'lab', 'nursing'];
  const actions = ['VIEW', 'CREATE', 'UPDATE', 'DELETE', 'SEARCH'];
  const methods = ['GET', 'POST', 'PUT', 'DELETE'];
  const statuses = [200, 200, 200, 201, 400, 404, 500];
  const bigAt = { 10: 1000000, 20: 1000000, 30: 1000000, 40: 1000000, 50: 1000000, 60: 15 * 1024 * 1024 };

  const coll = SRC.getCollection('api_audit_log');
  let batch = [];
  let missingSite = 0;
  for (let i = 0; i < TOTAL; i++) {
    const u = rand();
    let business = null; // null = missing customerId and customerBusinessId (1%)
    if (u >= 0.01) business = u < 0.71 ? 11 : 21;
    const doc = {
      _class: 'com.example.synthetic.ApiAuditLog',
      action: pick(actions),
      durationMs: Math.floor(rand() * 2000),
      endpoint: '/api/v1/' + pick(modules) + '/item/' + Math.floor(rand() * 1000),
      httpMethod: pick(methods),
      module: pick(modules),
      mpi: 'MPI-' + Math.floor(rand() * 90000 + 10000),
      patientId: NumberLong(String(Math.floor(rand() * 50000) + 1)),
      patientName: 'Synthetic Patient ' + Math.floor(rand() * 50000),
      performedBy: 'user' + Math.floor(rand() * 200),
      requestBody: '{"synthetic":true,"n":' + i + '}',
      requestParams: 'page=' + Math.floor(rand() * 20),
      responseStatus: pick(statuses),
      success: rand() < 0.92,
      timestamp: new Date(now - Math.floor(rand() * span)),
    };
    if (business !== null) {
      doc.customerId = NumberInt(business === 11 ? 1 : 2);
      // customerBusinessId is Int32 on half the documents and Int64 on the other half (type-fidelity test data).
      doc.customerBusinessId = rand() < 0.5 ? NumberInt(business) : NumberLong(String(business));
    }
    if (rand() >= 0.29) {
      doc.siteId = NumberInt(business === 21 ? 211 : pick([111, 112, 113]));
    } else {
      missingSite++;
    }
    if (rand() < 0.61) doc.responseBody = '{"synthetic":true,"ok":' + (rand() < 0.5) + '}';
    if (bigAt[i]) doc.requestBody = 'x'.repeat(bigAt[i]);
    batch.push(doc);
    if (batch.length === 500 || bigAt[i]) {
      coll.insertMany(batch, { ordered: false });
      batch = [];
    }
  }
  if (batch.length) coll.insertMany(batch, { ordered: false });
  MARKER.insertOne({ name: 'api_audit_log', seededAt: new Date(), docs: TOTAL });
  print('SEEDED api_audit_log: ' + TOTAL + ' docs');
}
indexes(SRC);

// Restore database: empty collection with the same indexes.
if (!DST.getCollectionNames().includes('api_audit_log')) DST.createCollection('api_audit_log');
indexes(DST);
print('indexes ready on both databases');
