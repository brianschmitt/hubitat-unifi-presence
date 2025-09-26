metadata {
    definition(name: 'Unifi', namespace: 'unifi', author: 'MC', importUrl: 'https://raw.githubusercontent.com/mikec85/hubitatdrivers/master/unifi/unifi-parent.groovy') {
        capability 'Initialize' // intialize()
        capability 'HealthCheck' // ping()
        capability 'Refresh' // refresh()

        attribute 'cookie', 'string'
        attribute 'csrf', 'string'
        attribute 'CookieValid', 'string'
        attribute 'api_path', 'string'
        attribute 'parent_status', 'string'

        command 'Login', null

        command 'CreateChildPresence', ['MAC', 'Label']
    }

    preferences {
        section('UniFi Controller Settings:') {
            input 'ip_addr', 'string', title:'IP Address or Hostname of UniFi Controller', description: 'e.g., 192.168.1.10', required: true, displayDuringSetup: true
            input 'url_port', 'string', title:'TCP Port (e.g., 8443, 443 for UDM Pro)', description: '', required: true, displayDuringSetup: true, defaultValue: '8443'
            input 'unifi_site', 'string', title:"UniFi Site Name (e.g., 'default')", description: '', required: true, displayDuringSetup: true, defaultValue: 'default'
            input 'username', 'string', title:'UniFi Controller Username', description: '', required: true, displayDuringSetup: true, defaultValue: 'admin'
            input 'password', 'password', title:'UniFi Controller Password', description: '', required: true, displayDuringSetup: true // Use 'password' type for secure input
            input 'timedelaycookie', 'number', title:'Interval (seconds) to check login validity', description: '', required: true, displayDuringSetup: true, defaultValue: '600'
            input name: 'logEnable', type: 'bool', title: 'Enable debug logging', defaultValue: true
            input name: 'UDMPro', type: 'bool', title: 'Enable if you have a UniFi OS product (e.g., UDM Pro)', defaultValue: false
        }
    }
}

// --- API Endpoint Constants ---
String apiLoginPath() { return '/api/login' }
String apiAuthLoginPath() { return  '/api/auth/login' } // For UDM Pro
String apiSelfPath() { return  '/self' }
String apiStaPath() { return '/stat/sta' } // For all or single clients
String apiDevicePath() { return  '/stat/device' } // For APs/Devices
String apiDevmgrPath() { return  '/cmd/devmgr' } // For device commands (restart)

void refresh() {
    logDebug "${device.displayName} - refresh() called. Refreshing parent status and all child devices."
    ping()

    getChildDevices().each { child ->
        if (child.hasCommand('refresh')) {
            try {
                child.refresh()
                logDebug "${device.displayName} - Triggered refresh on child: ${child.displayName}"
            } catch (e) {
                log.warn "${device.displayName} - Failed to refresh child ${child.displayName}: ${e.message}"
            }
        } else {
            logDebug "${device.displayName} - Child ${child.displayName} does not have a 'refresh' command."
        }
    }
}

// --- Child Creation Methods (Standardized) ---
def CreateChildPresence(String MAC, String label) {
    String deviceNetworkId = "${device.id}-${MAC}"
    def cd = getChildDevice(deviceNetworkId)
    if (!cd) {
        logDebug "${device.displayName} - Creating Unifi Child Presence device: ${label} (${MAC})"
        cd = addChildDevice( 'unifi', 'Unifi Child Presence', deviceNetworkId, [name: "${label}", isComponent: true])
    } else {
        logDebug "${device.displayName} - Unifi Child Presence device already exists: ${label} (${MAC})"
    }
    cd.setmac(MAC)
    return cd
}

// --- Initialization ---
void initialize() {
    logDebug "${device.displayName} - initialize()"
    SetURL() // Ensure API path is set before login attempt
    Login()
    runIn(timedelaycookie.toInteger(), ping)
}

// --- Centralized API Call Helpers ---
// Private helper for GET requests to UniFi API endpoints (prefixed with /s/{site}/)
private def _apiGet(String endpoint) {
    String apiPath = device.currentValue('api_path') ?: 'api'
    def fullUri = "https://${ip_addr}:${url_port}/${apiPath}/s/${unifi_site}${endpoint}"
    def currentCookie = device.currentValue('cookie')

    logDebug "${device.displayName} - _apiGet: ${fullUri}"

    def requestParams = [
        uri: fullUri,
        ignoreSSLIssues: true,
        headers: [
            Host: "${ip_addr}:${url_port}",
            Accept: '*/*',
            Cookie: "${currentCookie}"
        ]
    ]

    def responseData = null
    try {
        httpGet(requestParams) { response ->
            if (response?.status == 200) {
                logDebug "${device.displayName} - _apiGet response for ${endpoint}: ${response.data}"
                responseData = response.data
            } else if (response?.status == 401) {
                log.warn "${device.displayName} - _apiGet: Unauthorized (401) for ${endpoint}. Attempting re-login."
                Login() // Attempt re-login
            } else {
                log.warn "${device.displayName} - _apiGet: API call failed with status ${response?.status} for ${endpoint}. Response: ${response?.data}"
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        if (e.statusCode == 401) {
            log.warn "${device.displayName} - _apiGet: Unauthorized, attempting re-login."
            Login() // Attempt re-login
        } else if (e.statusCode != 400) { // ignore offline devices
            log.error "${device.displayName} - _apiGet: HTTP Error for ${endpoint}: ${e.message} (Status: ${e.statusCode})"
        }
    } catch (e) {
        log.error "${device.displayName} - _apiGet: Exception for ${endpoint}: ${e.message}"
    }
    return responseData
}

// Private helper for POST requests to UniFi API endpoints (prefixed with /s/{site}/)
private def _apiPost(String endpoint, String payload) {
    String apiPath = device.currentValue('api_path') ?: 'api'
    def fullUri = "https://${ip_addr}:${url_port}/${apiPath}/s/${unifi_site}${endpoint}"
    def currentCookie = device.currentValue('cookie')
    def currentCsrf = device.currentValue('csrf')

    logDebug "${device.displayName} - _apiPost: ${fullUri}, Payload: ${payload}"

    def requestParams = [
        uri: fullUri,
        ignoreSSLIssues: true,
        headers: [
            Host: "${ip_addr}:${url_port}",
            Accept: '*/*',
            Cookie: "${currentCookie}",
            'X-CSRF-Token': "${currentCsrf}"
        ],
        body: payload,
        requestContentType: 'application/json',
        contentType: 'application/json' // Ensure proper content type
    ]

    def responseData = null
    try {
        httpPost(requestParams) { response ->
            if (response?.status == 200) {
                logDebug "${device.displayName} - _apiPost response for ${endpoint}: ${response.data}"
                responseData = response.data
            } else if (response?.status == 401) {
                log.warn "${device.displayName} - _apiPost: Unauthorized (401) for ${endpoint}. Attempting re-login."
                Login()
            } else {
                log.warn "${device.displayName} - _apiPost: API call failed with status ${response?.status} for ${endpoint}. Response: ${response?.data}"
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        log.error "${device.displayName} - _apiPost: HTTP Error for ${endpoint}: ${e.message} (Status: ${e.statusCode})"
        if (e.statusCode == 401) {
            log.warn "${device.displayName} - _apiPost: Unauthorized, attempting re-login."
            Login()
        }
    } catch (Exception e) {
        log.error "${device.displayName} - _apiPost: Exception for ${endpoint}: ${e.message}"
    }
    return responseData
}

// --- HealthCheck Capability Implementation ---
def ping() {
    logDebug "${device.displayName} - Checking if cookie is valid..."
    def tempstatus = GetSelf()
    logDebug "${device.displayName} - ping response: ${tempstatus}"
    if (tempstatus && tempstatus.data && tempstatus.data[0]) { // More robust check
        sendEvent(name: 'CookieValid', value: 'true', descriptionText: "${device.displayName} - Cookie is Valid", isStateChange: true)
        sendEvent(name: 'parent_status', value: 'online', descriptionText: "${device.displayName} - Online", isStateChange: true)
        logDebug "${device.displayName} - Cookie is valid."
    } else {
        sendEvent(name: 'CookieValid', value: 'false', descriptionText: "${device.displayName} - Cookie Invalid, attempting re-login.", isStateChange: true)
        sendEvent(name: 'parent_status', value: 'offline', descriptionText: "${device.displayName} - Offline (Cookie Invalid)", isStateChange: true)
        log.warn "${device.displayName} - Cookie is invalid or session expired. Attempting re-login."
        Login()
    }
    runIn(timedelaycookie.toInteger(), ping)
}

def GetSelf() {
    String apiPath = device.currentValue('api_path') ?: 'api'
    // GetSelf is an exception as it uses the base /api path, not /s/{site}/
    def wxURI2 = "https://${ip_addr}:${url_port}/${apiPath}${apiSelfPath()}"
    def currentCookie = device.currentValue('cookie')

    logDebug "${device.displayName} - GetSelf URI: ${wxURI2}"

    def requestParams2 =
    [
        uri:  wxURI2,
        ignoreSSLIssues:  true,
        headers: [
                   Host: "${ip_addr}:${url_port}",
                   Accept: '*/*',
                   Cookie: "${currentCookie}"
                 ]
    ]
    def rdata = null
    try {
        httpGet(requestParams2) { response ->
            if (response?.status == 200) {
                logDebug "${device.displayName} - GetSelf response: ${response.data}"
                rdata = response.data
            } else if (response?.status == 401) {
                log.warn "${device.displayName} - GetSelf: Unauthorized (401), session likely expired. Letting ping handle re-login."
            } else {
                log.warn "${device.displayName} - GetSelf: API call failed with status ${response?.status}. Response: ${response?.data}"
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        log.error "${device.displayName} - GetSelf: HTTP Error: ${e.message} (Status: ${e.statusCode})"
    } catch (Exception e) {
        log.error "${device.displayName} - GetSelf: Exception: ${e.message}"
    }
    return rdata
}

def GetClientConnected(String mac) {
    return _apiGet("${apiStaPath()}/${mac}")
}

def GetAPStatus(String mac) {
    return _apiGet("${apiDevicePath()}/${mac}")
}

def GetAPStatus2(String ap_mac) {
    int count = 0
    def response = _apiGet(apiStaPath()) // Get all clients

    if (response && response.data && response.data instanceof List) {
        for (int i = 0; i < response.data.size() ; i++ ) { // Explicitly initialize i
            if ( response.data[i].ap_mac == ap_mac ) {
                count++
            }
        }
        logDebug "${device.displayName} - Connected client count for AP ${ap_mac}: ${count}"
    } else {
        log.warn "${device.displayName} - GetAPStatus2: No client data found or malformed response."
    }
    return count
}

def Child_RestartDevice(String mac) { // Used by child-device
    RestartDevice(mac)
}

def RestartDevice(String mac) {
    def payload = "{\"cmd\":\"restart\",\"mac\":\"${mac}\"}"
    return _apiPost(apiDevmgrPath(), payload)
}

def SetURL() {
    logDebug "${device.displayName} - Setting API Path based on UDMPro preference."
    String newApiPath = UDMPro ? 'proxy/network/api' : 'api'
    device.updateSetting('api_path', [value: newApiPath, type: 'String'])
    sendEvent(name: 'api_path', value: newApiPath, descriptionText: "${device.displayName} API Path set to: ${newApiPath}", isStateChange: false)
}

def Login() {
    logDebug "${device.displayName} - Attempting UniFi Controller login..."

    // Set URL first to ensure api_path is available for subsequent calls
    SetURL()
    String apiPathForLogin = UDMPro ? apiAuthLoginPath() : apiLoginPath()
    def loginUri = "https://${ip_addr}:${url_port}${apiPathForLogin}"

    def payload = "{\"username\":\"${username}\",\"password\":\"${password}\",\"remember\":\"true\"}"

    def requestParams =
    [
        uri:  loginUri,
        requestContentType: 'application/json',
        ignoreSSLIssues:  true,
        contentType: 'application/json',
        body: payload
    ]

    try {
        httpPost(requestParams) { response ->
            if (response?.status == 200) {
                logDebug "${device.displayName} - Login response: ${response.data}"

                def cookieString = response.getHeaders('Set-Cookie').collect { it.value.split(';')[0] }.join(';')
                def csrfToken = response.getHeaders('X-CSRF-Token').collect { it.value.split(';')[0] }.join('')

                sendEvent(name: 'cookie', value: cookieString, descriptionText: "${device.displayName} Cookie Updated", isStateChange: true)
                sendEvent(name: 'csrf', value: csrfToken, descriptionText: "${device.displayName} CSRF Token Updated", isStateChange: true)
                sendEvent(name: 'CookieValid', value: 'true', descriptionText: "${device.displayName} - Cookie is Valid (after login)", isStateChange: true)
                sendEvent(name: 'parent_status', value: 'online', descriptionText: "${device.displayName} - Online (Login Successful)", isStateChange: true)

                // Schedule token refresh - currently expires every 2 hrs
                scheduleTokenRefresh(60 * 120)
            } else {
                log.error "${device.displayName} - Login failed! Status: ${response?.status}. Response: ${response?.data}"
                sendEvent(name: 'CookieValid', value: 'false', descriptionText: "${device.displayName} - Login Failed", isStateChange: true)
                sendEvent(name: 'parent_status', value: 'offline', descriptionText: "${device.displayName} - Offline (Login Failed)", isStateChange: true)
            }
        }
    } catch (groovyx.net.http.HttpResponseException e) {
        log.error "${device.displayName} - Login: HTTP Error: ${e.message} (Status: ${e.statusCode})"
        sendEvent(name: 'CookieValid', value: 'false', descriptionText: "${device.displayName} - Login Failed (HTTP Error ${e.statusCode})", isStateChange: true)
        sendEvent(name: 'parent_status', value: 'offline', descriptionText: "${device.displayName} - Offline (HTTP Error ${e.statusCode})", isStateChange: true)
    } catch (Exception e) {
        log.error "${device.displayName} - Login: Exception: ${e.message}"
        sendEvent(name: 'CookieValid', value: 'false', descriptionText: "${device.displayName} - Login Failed (Exception)", isStateChange: true)
        sendEvent(name: 'parent_status', value: 'offline', descriptionText: "${device.displayName} - Offline (Exception)", isStateChange: true)
    }
}

// --- Uninstall Handler ---
def uninstalled() {
    log.info "${device.displayName} - Uninstalling. Removing all child devices."
    removeChildDevices(getChildDevices())
}

private removeChildDevices(delete) {
    delete.each {
        logDebug "${device.displayName} - Removing child device: ${it.displayName} (${it.deviceNetworkId})"
        deleteChildDevice(it.deviceNetworkId)
    }
}

private void scheduleTokenRefresh(Integer expiresInSeconds = null) {
    unschedule('Login')
    def refreshDelaySeconds
    if (expiresInSeconds) {
        refreshDelaySeconds = (expiresInSeconds * 0.8).toInteger()
        if (refreshDelaySeconds < 60) { refreshDelaySeconds = 60 }
    } else {
        def nowMillis = now()
        def expiryMillis = atomicState.tokenExpiresAt
        if (expiryMillis > nowMillis) {
            def remainingMillis = expiryMillis - nowMillis
            refreshDelaySeconds = (remainingMillis / 1000 * 0.8).toInteger()
            if (refreshDelaySeconds < 60) { refreshDelaySeconds = 60 }
        } else {
            logWarn 'Token already expired, attempting immediate refresh.'
            Login()
            return
        }
    }

    logDebug "Scheduling token refresh in ${refreshDelaySeconds} seconds."
    runIn(refreshDelaySeconds, Login, [overwrite: true])
}

private void logDebug(String msg) { if (settings.logEnable) { log.debug "${msg }" } }
