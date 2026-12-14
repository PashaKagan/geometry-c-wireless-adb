**Repo:** andreknieriem/open-headunit
**Title:** Dongle (AAWireless) never detected on Android 5.1 — `usb_device_filter.xml` lacks a bare Google-VID rule for the idle (0x4EE1) state

> Follow-up to my earlier report #397 — I got ADB onto the head unit and found the concrete cause.

---

### Summary
Headunit Revived never launches when an AAWireless dongle is connected on my head unit, because the dongle's **idle (pre-AOA)** USB descriptor isn't matched by any rule in `res/xml/usb_device_filter.xml`. A wired phone works, because it enumerates directly in AOA mode. The fix is to add a bare `<usb-device vendor-id="6353" />` rule (this is exactly what the last-known-good HUR 7.2.3 has).

### Environment
- **Head unit:** Geely Geometry C (2022), ECARX/MediaTek, **Android 5.1 (API 22)**, **not rooted**, SELinux disabled.
- **Dongle:** AAWireless Two, firmware 11.3.0.
- **Apps tested:** Headunit Revived **4.0.0-beta1** (fails), HUR **9.0** (fails the same way), HUR **7.2.3** (works). Verified over ADB on the unit itself.

### The dongle's idle descriptor (captured live)
```
UsbDevice[ mVendorId=6353 (0x18D1)  mProductId=20193 (0x4EE1)
           mClass=0  mSubclass=0  mProtocol=0  mManufacturerName=AAWireless ]
```
Before any app talks to it, the dongle sits at **0x18D1:0x4EE1, class 0**. An app has to receive `USB_DEVICE_ATTACHED` for this state and run the AOA `controlTransfer` handshake to flip it to accessory mode (0x18D1:**0x2D00**). If no app matches the idle descriptor, the dongle is never kicked into AOA and nothing connects.

### What the filters contain
**Revived 4.0.0-beta1** — `res/xml/usb_device_filter.xml`:
```xml
<usb-device product-id="11520" vendor-id="6353" />   <!-- 0x2D00 AOA only -->
<usb-device product-id="11521" vendor-id="6353" />   <!-- 0x2D01 AOA+ADB only -->
<usb-device class="255" protocol="0" subclass="255" />
<usb-device class="255" protocol="1" subclass="66" />
<usb-device class="6"   protocol="1" subclass="1" />
<usb-device class="224" protocol="3" subclass="1" />
<usb-device class="239" protocol="1" subclass="4" />
<usb-device class="8"   protocol="1" subclass="6" />
```
There's **no bare Google-VID rule**, and the idle dongle (product-id 20193, class 0) matches none of the above. So `USB_DEVICE_ATTACHED` never fires for Revived → it never starts the AOA handshake → no session.

**HUR 7.2.3 (works)** has this, which matches the idle dongle:
```xml
<usb-device vendor-id="6353" />
```

### Why a wired phone works but the dongle doesn't
A phone negotiates AOA and enumerates directly as 0x18D1:0x2D00, which the existing `product-id="11520"` rule matches. Only the **dongle's idle 0x4EE1 state** needs the bare vendor rule — which is why wired is fine but wireless never starts.

### Fix
Add to `res/xml/usb_device_filter.xml`:
```xml
<usb-device vendor-id="6353" />
```
I rebuilt both Revived 4.0.0-beta1 and HUR 9.0 with this single addition (repacked + re-signed). **Both then receive the idle attach and launch**, confirming the filter is the gate.

### Remaining issue on this old unit (likely separate)
After the filter fix, on my Android-5.1 unit the patched builds launch but don't complete a session: HUR 9.0's transport service tears down shortly after start, and Revived drops into `OnboardingActivity` instead of connecting. These look like separate Android-5.1 / newer-runtime problems, not the filter. The **filter regression itself is device-independent** and affects any car whose dongle idles at 0x18D1:0x4EE1. I can provide logs for the session-teardown behavior if that's useful to track separately.

### Evidence
Decoded `usb_device_filter.xml` from all three versions, the live idle→AOA enumeration trace (serial redacted), and the post-fix launch logs are available — I can attach or paste any of them here.
