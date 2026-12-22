package persistence

import (
	"encoding/json"
	"errors"
	"fmt"
	"os"
	"path/filepath"
)

// WriteJSONAtomic writes v as JSON to a temporary file, flushes buffers to disk,
// and atomically replaces dstPath, preserving any existing valid file on failure.
func WriteJSONAtomic(dstPath string, v any) error {
	data, err := json.MarshalIndent(v, "", "  ")
	if err != nil {
		return fmt.Errorf("marshal state: %w", err)
	}
	return writeBytesAtomic(dstPath, data)
}

// ReadJSONValidated reads and unmarshals JSON from path, optionally validating it.
func ReadJSONValidated[T any](path string, validate func(T) error) (T, error) {
	var zero T
	data, err := os.ReadFile(path)
	if err != nil {
		return zero, err
	}
	if len(data) == 0 {
		return zero, errors.New("state file is empty")
	}
	var val T
	if err := json.Unmarshal(data, &val); err != nil {
		return zero, fmt.Errorf("corrupted state json: %w", err)
	}
	if validate != nil {
		if err := validate(val); err != nil {
			return zero, fmt.Errorf("invalid state: %w", err)
		}
	}
	return val, nil
}

func EnsureSecureDir(dir string) error {
	if err := os.MkdirAll(dir, 0o700); err != nil {
		return fmt.Errorf("create dir %q: %w", dir, err)
	}
	return applyRestrictedDirACL(filepath.Clean(dir))
}
