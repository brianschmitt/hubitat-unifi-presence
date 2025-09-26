metadata {
    definition(name: 'Unifi Child Presence', namespace: 'unifi', author: 'MC', importUrl: 'https://raw.githubusercontent.com/mikec85/hubitatdrivers/master/unifi/unifi-child-presence.groovy') {
        capability 'PresenceSensor' // presence attribute
        capability 'Initialize' // initalize()
        capability 'Refresh' // refresh()

        attribute 'name', 'string'
        attribute 'ip', 'string'
        attribute 'lastSeen', 'string'
        attribute 'network', 'string'
        attribute 'essid', 'string'
        attribute 'connectionName', 'string'
        attribute 'connectionMac', 'string'
    }

    preferences {
        section('Device Settings:') {
            input 'mac_addr', 'string', title:'Mac Address of Client to Track', description: '', required: true, displayDuringSetup: true, defaultValue: ''
            input 'timedelay', 'number', title:'Number of seconds before rechecking when present', description: '', required: true, displayDuringSetup: true, defaultValue: '600'
            input 'timedelayAway', 'number', title:'Number of seconds before rechecking when away', description: '', required: true, displayDuringSetup: true, defaultValue: '600'
            input name: 'logEnable', type: 'bool', title: 'Enable debug logging', defaultValue: false
        }
    }
}

void installed() {
    logDebug "${device.displayName} - installed()"
    initialize()
}

void initialize() {
    logDebug "${device.displayName} - initialize() called for ${device.displayName}"
    unschedule()
    refresh()
}

void setmac(String MAC) {
    device.updateSetting('mac_addr', [value: "${MAC}", type: 'string'])
    logDebug "${device.displayName} - Mac Address preference set to: ${MAC}"
}

void refresh() {
    logDebug "${device.displayName} - refresh() called."
    unschedule()

    def client = parent.GetClientConnected(mac_addr)
    def isPresent = false
    def nextDelay = timedelay.toInteger()

    logDebug "${device.displayName} (MAC: ${mac_addr}) - Raw API response: ${client}"

    if (client && client.data && client.data[0] != null) {
        def clientData = client.data[0]
        isPresent = true

        sendEvent(name: 'name', value: clientData.name, descriptionText: "${device.displayName} Name: ${clientData.name}", isStateChange: false)
        sendEvent(name: 'ip', value: clientData.ip, descriptionText: "${device.displayName} IP: ${clientData.ip}", isStateChange: false)
        def readableDate = new Date((clientData.last_seen as long) * 1000)
        sendEvent(name: 'lastSeen', value: readableDate.toString(), descriptionText: "${device.displayName} Last Seen: ${readableDate}", isStateChange: false)
        sendEvent(name: 'network', value: clientData.network, isStateChange: false)
        sendEvent(name: 'essid', value: clientData?.essid ?: 'Wired', isStateChange: false)
        sendEvent(name: 'connectionName', value: clientData.last_uplink_name, isStateChange: false)
        sendEvent(name: 'connectionMac', value: clientData.last_uplink_mac, isStateChange: false)
    } else {
        isPresent = false
        logDebug "${device.displayName} (MAC: ${mac_addr}) - Client data not found or empty, assuming not present."
        // Clear non-presence specific attributes when not present
        sendEvent(name: 'name', value: 'N/A', isStateChange: false)
        sendEvent(name: 'ip', value: 'N/A', isStateChange: false)
        sendEvent(name: 'lastSeen', value: 'N/A', isStateChange: false)
        sendEvent(name: 'network', value: 'N/A', isStateChange: false)
        sendEvent(name: 'essid', value: 'N/A', isStateChange: false)
        sendEvent(name: 'connectionName', value: 'N/A', isStateChange: false)
        sendEvent(name: 'connectionMac', value: 'N/A', isStateChange: false)
    }

    String currentPresence = device.currentValue('presence')
    String newPresenceValue = isPresent ? 'present' : 'not present'

    // Only send a presence event if the status has actually changed
    if (currentPresence != newPresenceValue) {
        log.info "${device.displayName} (MAC: ${mac_addr}) - Presence changed from ${currentPresence ?: 'unknown'} to ${newPresenceValue}, data: ${clientData}"
        sendEvent(name: 'presence', value: newPresenceValue, descriptionText: "${device.displayName} is ${newPresenceValue.toUpperCase()}", isStateChange: true)
    } else {
        logDebug "${device.displayName} (MAC: ${mac_addr}) - Presence unchanged: ${newPresenceValue}"
    }

    if (isPresent) {
        nextDelay = timedelay.toInteger()
    } else {
        nextDelay = timedelayAway.toInteger()
    }

    runIn(nextDelay, refresh)
}

private void logDebug(String msg) { if (settings.logEnable) { log.debug "${msg }" } }
