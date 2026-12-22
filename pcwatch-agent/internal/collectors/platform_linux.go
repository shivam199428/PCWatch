//go:build linux

package collectors

func NewPlatformCollector() Collector {
	return NewLinuxCollector()
}
