//go:build linux

package persistence

import (
	"fmt"
	"os"
	"path/filepath"
)

func writeBytesAtomic(dstPath string, data []byte) error {
	dir := filepath.Dir(dstPath)
	if err := EnsureSecureDir(dir); err != nil {
		return err
	}

	tmpFile, err := os.CreateTemp(dir, ".pcwatch-tmp-*")
	if err != nil {
		return fmt.Errorf("create temp file: %w", err)
	}
	tmpPath := tmpFile.Name()
	cleanupTmp := true
	defer func() {
		if cleanupTmp {
			_ = os.Remove(tmpPath)
		}
	}()

	if err := tmpFile.Chmod(0o600); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("chmod temp file: %w", err)
	}

	if _, err := tmpFile.Write(data); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("write temp file: %w", err)
	}

	// fsync temp file contents before atomic rename
	if err := tmpFile.Sync(); err != nil {
		_ = tmpFile.Close()
		return fmt.Errorf("fsync temp file: %w", err)
	}
	if err := tmpFile.Close(); err != nil {
		return fmt.Errorf("close temp file: %w", err)
	}

	if err := os.Rename(tmpPath, dstPath); err != nil {
		return fmt.Errorf("atomic rename %q -> %q: %w", tmpPath, dstPath, err)
	}
	cleanupTmp = false

	// fsync parent directory to persist rename metadata durably
	dirHandle, err := os.Open(dir)
	if err != nil {
		return fmt.Errorf("open parent dir for fsync: %w", err)
	}
	defer dirHandle.Close()
	if err := dirHandle.Sync(); err != nil {
		return fmt.Errorf("fsync parent dir: %w", err)
	}
	return nil
}

func applyRestrictedDirACL(path string) error {
	return os.Chmod(path, 0o700)
}
