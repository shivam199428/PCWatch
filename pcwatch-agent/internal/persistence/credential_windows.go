//go:build windows

package persistence

func ProtectCredential(plaintext []byte) ([]byte, error) {
	return ProtectLocalMachine(plaintext)
}

func UnprotectCredential(blob []byte) ([]byte, error) {
	return UnprotectLocalMachine(blob)
}
