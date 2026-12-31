# DirectVC Azure Ubuntu Signaling Server Setup & Operations Manual (`vm.md`)

This guide provides the complete, self-contained walkthrough to provision, configure, and operate the 24/7 DirectVC signaling server on a free/low-cost Azure Ubuntu VM.

---

## 1. Azure VM Provisioning (Azure Portal)

### 1.1 Basics Tab
1. Navigate to [portal.azure.com](https://portal.azure.com) $\rightarrow$ **Virtual machines** $\rightarrow$ **Create** $\rightarrow$ **Azure virtual machine**.
2. Configure the following parameters:
   * **Subscription:** Your active subscription (Free Trial / Pay-As-You-Go).
   * **Resource group:** Create new $\rightarrow$ `directvc-rg`.
   * **Virtual machine name:** `directvc-vm`
   * **Region:** Choose a region close to your users.
   * **Availability options:** *No infrastructure redundancy required*.
   * **Security type:** *Standard*.
   * **Image:** **Ubuntu Server 24.04 LTS - x64 Gen2** (or 22.04 LTS).
   * **Size:** **Standard_B2s** (2 vCPUs, 4 GiB RAM) or **Standard_B1s** (1 vCPU, 1 GiB RAM).
   * **Authentication type:** **Password** (or SSH public key).
   * **Username:** `azureuser`
   * **Password:** Enter a secure password.

### 1.2 Inbound Firewall Rules (CRITICAL)
Under **Public inbound ports**:
* Select **Allow selected ports**.
* Check all three required ports:
  - [x] **SSH (22)** — Remote terminal administration.
  - [x] **HTTP (80)** — Let's Encrypt automated ACME HTTP-01 challenge.
  - [x] **HTTPS (443)** — Secure encrypted WebSocket (`wss://`) traffic.

### 1.3 Networking Tab
* **Virtual network / Subnet:** Leave as default.
* **Public IP:** Leave as *(new) directvc-vm-ip* (Standard SKU static IP).
* **NIC network security group:** **Basic**.
* Click **Review + create** $\rightarrow$ **Create**.

---

## 2. Assigning Your Free Azure Domain Name

You do not need to purchase a custom domain. Azure provides a free fully-qualified domain name (FQDN):

1. Go to your VM resource $\rightarrow$ click on the **Public IP address** link in the overview.
2. In the left sidebar, click **Configuration**.
3. Under **DNS name label**, enter a unique prefix (e.g. `your-dns-label`).
4. Click **Save**.
5. Your permanent public domain is now:
   ```text
   your-dns-label.<region>.cloudapp.azure.com
   ```
   *(e.g., `your-dns-label.centralindia.cloudapp.azure.com`)*

---

## 3. Local Binary Compilation & Transfer

On your local development machine (inside `~/src/directvc`):

### 3.1 Cross-Compile for 64-bit Linux
```bash
cd server
CGO_ENABLED=0 GOOS=linux GOARCH=amd64 go build -ldflags="-s -w" -o directvc .
```

### 3.2 Copy Binary to Azure VM
```bash
scp directvc azureuser@your-dns-label.<region>.cloudapp.azure.com:~/
```
*(Or use your VM's public IP address instead of the domain).*

---

## 4. Azure VM Configuration (Via SSH)

SSH into your VM:
```bash
ssh azureuser@your-dns-label.<region>.cloudapp.azure.com
```

### 4.1 Install Caddy (Automated Free Let's Encrypt HTTPS / WSS)
Run the following script to install Caddy:
```bash
sudo apt update && sudo apt install -y debian-keyring debian-archive-keyring apt-transport-https curl
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/gpg.key' | sudo gpg --dearmor -o /usr/share/keyrings/caddy-stable-archive-keyring.gpg
curl -1sLf 'https://dl.cloudsmith.io/public/caddy/stable/debian.deb.txt' | sudo tee /etc/apt/sources.list.d/caddy-stable.list
sudo apt update && sudo apt install -y caddy
```

### 4.2 Configure Caddyfile
Edit `/etc/caddy/Caddyfile`:
```bash
sudo nano /etc/caddy/Caddyfile
```

Replace its contents with:
```caddy
your-dns-label.<region>.cloudapp.azure.com {
    reverse_proxy 127.0.0.1:8787
}
```
*(Ensure you substitute your exact Azure domain name).*

Save and exit (`Ctrl+O`, `Enter`, `Ctrl+X`), then reload Caddy:
```bash
sudo systemctl restart caddy
```
*(Caddy will automatically obtain a trusted Let's Encrypt SSL certificate within ~5 seconds).*

### 4.3 Install the DirectVC Binary
```bash
chmod +x directvc
sudo mv directvc /usr/local/bin/
```

### 4.4 Create the 24/7 Systemd Service
Create `/etc/systemd/system/directvc.service`:
```bash
sudo nano /etc/systemd/system/directvc.service
```

Paste the configuration:
```ini
[Unit]
Description=DirectVC Signaling Daemon
After=network.target

[Service]
Type=simple
User=azureuser
ExecStart=/usr/local/bin/directvc serve
Restart=always
RestartSec=3s
LimitNOFILE=4096

[Install]
WantedBy=multi-user.target
```
*(Ensure `User=azureuser` matches your Ubuntu username).*

Enable and start the service:
```bash
sudo systemctl daemon-reload
sudo systemctl enable --now directvc
```

Verify service status:
```bash
sudo systemctl status directvc
```
You should see `Active: active (running)` and listening on `127.0.0.1:8787`.

---

## 5. One-Time Device Pairing Runbook

Your permanent, 24/7 signaling endpoint is:
```text
wss://your-dns-label.<region>.cloudapp.azure.com/ws
```

### 5.1 Open the Pairing Window
On the Azure VM, open the 10-minute pairing window:
```bash
directvc pair
```
*Output: `Pairing slot opened for 10 minutes`*

### 5.2 Submit from Both Phones
1. Open DirectVC on Phone A (OnePlus 12R) and Phone B (Galaxy S24).
2. Enter `wss://your-dns-label.<region>.cloudapp.azure.com/ws` in the Server Address field.
3. Tap **Pair** on both phones.
4. Both phones will exchange nonces through the VM and display an identical 8-digit verification code.
5. Verify the code on a live voice call and tap **Match** on both phones.

### 5.3 Approve on the Azure VM
On the Azure VM terminal, verify and lock the pairing:
```bash
# Check pending code:
directvc pending

# Approve the pairing:
directvc approve <8-digit-code>
```
The pair is added to `~/.config/directvc/approved_pairs.json` with strict `0600` permissions. Other pairs are not changed.

### 5.4 List and Remove Pairs
```bash
directvc list                 # approved pairs with their IDs
directvc revoke <pair-id>     # remove one pair
directvc revoke               # remove every pair
```
This stops signaling and new calls within about 2 seconds. It does not end a call already in progress, because its media does not pass through the daemon.

---

## 6. Daily Operations & Troubleshooting

### Check Daemon Health
```bash
sudo systemctl status directvc
```

### View Live Daemon Logs
```bash
sudo journalctl -u directvc -f
```

### View Caddy Access & SSL Logs
```bash
sudo journalctl -u caddy -f
```

### Restart Service (If Updating Binary)
```bash
# Transfer new binary, then:
chmod +x directvc
sudo mv directvc /usr/local/bin/
sudo systemctl restart directvc
```

### Test Public Endpoint Reachability
From your local machine:
```bash
curl -i https://your-dns-label.<region>.cloudapp.azure.com/ws
```
*(Should return HTTP 400 or WebSocket upgrade response, confirming TLS and routing are active).*

---

## 7. Updating to 2.2 and Rolling Back

Version 2.2 lets one phone have several pairs. Update the server first, then every phone.

### Update
```bash
cp -a ~/.config/directvc ~/directvc-config-backup    # before installing the new binary
```
Then replace the binary as in section 6. The first start copies the existing pair from `approved_keys.json` into `approved_pairs.json`. Check it with `directvc list`.

* An old app keeps working with another old app while it is in only one pair.
* An old and an updated phone cannot call each other. Update both.

### Roll Back
Install the old binary again. It reads `approved_keys.json`, so it knows only the original pair, and none if a pair was removed under 2.2.

This helps only phones that still have the old app. A 2.2 app shows everyone as not available on the old server and cannot call. Going back to the old app on such a phone means pairing again. So check calls after updating the server and before updating the phones.

### Update Again After a Rollback
If the old version changed the pair, its file replaces the pairs saved earlier, and the server prints a message. If the old version ended up with the same pair as before, 2.2 cannot tell that anything was removed. So **if you revoked a phone during the rollback, run `directvc list` and revoke its pairs again.**
