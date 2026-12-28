package tv.tellyport.shizuku;

interface IForceStopService {
    boolean forceStopPackage(String packageName) = 1;
    /** What `cmd wifi list-networks` prints: saved networks' ids and names, no passwords. */
    String listWifiNetworks() = 2;
    /** What `cmd wifi status` prints. */
    String wifiStatus() = 3;
    /** Joins a network saved on the device, by its id. */
    boolean joinWifiNetwork(int networkId) = 4;
    /** Sets the device's system time zone to a validated IANA zone id. */
    boolean setTimeZone(String timeZoneId) = 5;
    void destroy() = 16777114;
}
