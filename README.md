# **Shelfify**

**Shelfify** is an Android app for **managing groceries**, **tracking expiration dates**, and **reducing food waste**.  
Scan barcodes or add items manually, get notified before food spoils, and share a live inventory with your household using **Datagroups**.  
All data is synchronized through a dedicated **Spring Boot API**.

---

## ✨ Features

### 🧺 Smart Food Management
- ✅ **Add & Aggregate Products:** Track items by EAN, product name, quantity, and expiration date (identical items with the same expiration date are merged automatically)
- ✅ **Automatic Product Lookup:** Resolves unknown barcodes automatically via the **Open Food Facts API**, with support for custom product names when an item isn't listed
- ✅ **FIFO Removal:** Removing a quantity automatically deducts from the oldest expiration dates first
- ✅ **Expiration Overview & Color Coding:** Filter products expiring within a custom number of days and spot spoiled/expiring items at a glance
- ✅ **Search & Group-Scoped Renaming:** Filter inventory by name and rename products specifically for your Datagroup without affecting other users

### 📷 Barcode Scanner
- ✅ Fast barcode scanning powered by **Google ML Kit** & **CameraX**
- ✅ Built-in flashlight toggle and instant switch to manual EAN entry

### 👥 Datagroups (Shared Households)
- ✅ Share a live food inventory across multiple devices and users
- ✅ Invite household members via **6-digit email invitation codes**
- ✅ **Block unwanted invitations** to prevent spam from specific groups
- ✅ Member overview with **group owner controls** (kick members) and seamless switching back to your personal group upon leaving

### 📧 Email & Notifications
- ✅ **6-digit email verification** with expiration and rate-limit protection
- ✅ Configurable **email reminders** for expiring groceries

### 🍳 AI Recipes *(in progress)*
- 🔄 Generate recipe ideas based on your currently available ingredients *(currently disabled in UI while under development)*

### 🔒 Security & Connectivity
- ✅ **JWT Authentication:** Short-lived Access Tokens & Refresh Tokens via Bearer headers (with seamless migration for legacy app installs)
- ✅ **HTTPS Enforcement:** Production builds strictly communicate over HTTPS, while debug builds automatically target your local development server
- ✅ **Connection Guard:** Automatic server reachability monitoring with an offline lock screen, auto-retry, and account-recovery protection on rejected credentials
- ✅ **Full Account Deletion:** Permanently wipe your account and personal data directly from the settings
- 🔄 Encrypted `SharedPreferences` for local token storage *(planned – Issue #19)*

---

## 🛠️ Tech Stack

- **Android App:** Kotlin, Coroutines (`lifecycleScope`), Material Components, CameraX, Google ML Kit (Barcode Scanning), OkHttp3, Gson
- **Backend:** Kotlin, Spring Boot, Spring Security (JWT), Spring Data JPA / Hibernate, Open Food Facts REST API
