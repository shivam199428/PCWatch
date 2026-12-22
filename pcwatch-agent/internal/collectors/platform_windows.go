//go:build windows

package collectors

func NewPlatformCollector() Collector {
	return NewWindowsCollector()
}
