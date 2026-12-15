package platform

type Key string

func Text(key Key, args ...any) string {
	if len(args) == 1 {
		switch value := args[0].(type) {
		case string:
			return localizedString(key, value)
		case int:
			return localizedCount(key, value)
		}
	}
	return localizedString(key, "")
}
