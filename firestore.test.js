const {
  initializeTestEnvironment,
  assertFails,
  assertSucceeds,
} = require("@firebase/rules-unit-testing");
const { test, before, after, beforeEach } = require("node:test");
const fs = require("node:fs");

let testEnv;
const PROJECT_ID = process.env.GCP_PROJECT || "demo-no-project";
const DRIVER_UID = "driver_101";
const OTHER_UID = "driver_202";
const ADMIN_UID = "admin_001";
const ADMIN_EMAIL = "appcasanare2027@gmail.com";

const [emulatorHost, emulatorPortStr] = (process.env.FIRESTORE_EMULATOR_HOST || "127.0.0.1:8085").split(":");
const emulatorPort = parseInt(emulatorPortStr, 10);

function baseProfilePayload(uid, overrides = {}) {
  const now = new Date(Date.now() - 1000);
  return {
    userId: uid,
    email: "driver@example.com",
    displayName: "Conductor",
    activated: false,
    vehicleType: "CARRO",
    maxPickupMeters: 1500,
    maxTripMeters: 20000,
    minPricePerKm: 2500,
    minFare: 10000,
    minPassengerRating: 4.0,
    minPassengerTrips: 10,
    excludeStops: true,
    excludeNotes: true,
    passengersOnly: true,
    voiceEnabled: true,
    airportHighValueThreshold: 120000,
    airportMinFare: 120000,
    airportAutoAccept: true,
    cooldownNoDisponibleMs: 30000,
    createdAt: now,
    updatedAt: now,
    ...overrides,
  };
}

before(async () => {
  const rules = fs.readFileSync("./firestore.rules", "utf8");
  testEnv = await initializeTestEnvironment({
    projectId: PROJECT_ID,
    firestore: {
      rules,
      host: emulatorHost,
      port: emulatorPort,
    },
  });
});

after(async () => {
  if (testEnv) {
    await testEnv.cleanup();
  }
});

beforeEach(async () => {
  if (testEnv) {
    await testEnv.clearFirestore();
  }
});

test("Unauthenticated users cannot read or write any collection", async () => {
  const unauthDb = testEnv.unauthenticatedContext().firestore();
  await assertFails(unauthDb.collection("users").doc(DRIVER_UID).get());
  await assertFails(unauthDb.collection("activation_codes").doc("RP-TEST-01").get());
  await assertFails(
    unauthDb.collection("users").doc(DRIVER_UID).set(baseProfilePayload(DRIVER_UID))
  );
});

test("Driver can create own unactivated profile, cannot self-activate without valid code", async () => {
  const driverDb = testEnv.authenticatedContext(DRIVER_UID, { email: "driver@example.com", email_verified: true }).firestore();

  // Cannot create profile already activated
  await assertFails(
    driverDb.collection("users").doc(DRIVER_UID).set(baseProfilePayload(DRIVER_UID, { activated: true }))
  );

  // Can create unactivated profile
  await assertSucceeds(
    driverDb.collection("users").doc(DRIVER_UID).set(baseProfilePayload(DRIVER_UID))
  );

  // Cannot forge activation without redeeming a real code
  await assertFails(
    driverDb.collection("users").doc(DRIVER_UID).update({
      activated: true,
      activationCode: "FAKE-9999",
      boundDeviceId: "dev_1234",
      updatedAt: new Date(Date.now() - 500),
    })
  );
});

test("Admin creates activation code and driver redeems it atomically bound to device", async () => {
  const adminDb = testEnv.authenticatedContext(ADMIN_UID, { email: ADMIN_EMAIL, email_verified: true }).firestore();
  const driverDb = testEnv.authenticatedContext(DRIVER_UID, { email: "driver@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);

  // Non-admin cannot create activation code
  await assertFails(
    driverDb.collection("activation_codes").doc("RP-9999").set({
      code: "RP-9999",
      status: "ACTIVE",
      createdByUid: DRIVER_UID,
      createdAt: now,
      updatedAt: now,
    })
  );

  // Admin creates code
  await assertSucceeds(
    adminDb.collection("activation_codes").doc("RP-2026-ALPHA").set({
      code: "RP-2026-ALPHA",
      status: "ACTIVE",
      createdByUid: ADMIN_UID,
      note: "Conductor VIP",
      createdAt: now,
      updatedAt: now,
    })
  );

  // Driver creates unactivated profile
  await assertSucceeds(
    driverDb.collection("users").doc(DRIVER_UID).set(baseProfilePayload(DRIVER_UID))
  );

  // Atomic batch redemption binding UID + deviceId
  const batch = driverDb.batch();
  const codeRef = driverDb.collection("activation_codes").doc("RP-2026-ALPHA");
  const userRef = driverDb.collection("users").doc(DRIVER_UID);
  const redeemTime = new Date(Date.now() - 500);
  batch.update(codeRef, {
    status: "REDEEMED",
    redeemedByUid: DRIVER_UID,
    redeemedDeviceId: "dev_pixel_88",
    redeemedAt: redeemTime,
    updatedAt: redeemTime,
  });
  batch.update(userRef, {
    activated: true,
    activationCode: "RP-2026-ALPHA",
    boundDeviceId: "dev_pixel_88",
    driverName: "Carlos Méndez",
    phone: "3105551234",
    plate: "ABC123",
    updatedAt: redeemTime,
  });
  await assertSucceeds(batch.commit());

  // Other user cannot reuse the redeemed code
  const otherDb = testEnv.authenticatedContext(OTHER_UID, { email: "other@example.com", email_verified: true }).firestore();
  await assertFails(
    otherDb.collection("activation_codes").doc("RP-2026-ALPHA").update({
      status: "REDEEMED",
      redeemedByUid: OTHER_UID,
      redeemedDeviceId: "dev_other",
      redeemedAt: redeemTime,
      updatedAt: redeemTime,
    })
  );
});

test("Blocked zones and scan events are strictly isolated per user", async () => {
  const driverDb = testEnv.authenticatedContext(DRIVER_UID, { email: "driver@example.com", email_verified: true }).firestore();
  const otherDb = testEnv.authenticatedContext(OTHER_UID, { email: "other@example.com", email_verified: true }).firestore();
  const now = new Date(Date.now() - 1000);

  await assertSucceeds(
    driverDb.collection("users").doc(DRIVER_UID).collection("blocked_zones").doc("zone_1").set({
      userId: DRIVER_UID,
      name: "Zona Roja Centro",
      keywords: ["centro", "calle 19"],
      latitude: 4.6097,
      longitude: -74.0817,
      radiusMeters: 900,
      enabled: true,
      createdAt: now,
      updatedAt: now,
    })
  );

  await assertSucceeds(
    driverDb.collection("users").doc(DRIVER_UID).collection("scan_events").doc("evt_1").set({
      userId: DRIVER_UID,
      action: "CONTRAOFERTA",
      summary: "Contraoferta enviada a $15000",
      pickupMeters: 900,
      tripMeters: 4200,
      totalMeters: 5100,
      fare: 11000,
      counterFare: 15000,
      pricePerKm: 2156,
      createdAt: now,
    })
  );

  // Cross-user read/write blocked
  await assertFails(otherDb.collection("users").doc(DRIVER_UID).collection("blocked_zones").get());
  await assertFails(otherDb.collection("users").doc(DRIVER_UID).collection("scan_events").get());
});
