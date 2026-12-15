package platform

type Key string

func Text(key Key) string {
	if key == "paired_with" || key == "devices_found" {
		return ""
	}
	return localizedString(key, "")
}

func PairedWith(name string) string {
	return localizedString("paired_with", name)
}

func DevicesFound(count int32) string {
	return localizedCount("devices_found", count)
}
