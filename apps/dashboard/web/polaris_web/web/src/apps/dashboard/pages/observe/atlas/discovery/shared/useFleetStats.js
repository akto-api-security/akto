import { useEffect, useState } from "react";
import settingRequests from "@/apps/dashboard/pages/settings/api";

// The Devices & employees page's own source: AI and managed device counts in the scope.
export default function useFleetStats(deviceScope) {
    const [stats, setStats] = useState({ devicesWithAi: null, managedDevices: null });
    useEffect(() => {
        let ignore = false;
        settingRequests.fetchEndpointShieldStats({ deviceScope })
            .then((res) => { if (!ignore) setStats({ devicesWithAi: res?.deviceStats?.devicesWithAiTools ?? null, managedDevices: res?.deviceStats?.managedDevices ?? null }); })
            // Null shows as unavailable.
            .catch(() => { if (!ignore) setStats({ devicesWithAi: null, managedDevices: null }); });
        return () => { ignore = true; };
    }, [deviceScope]);
    return stats;
}
