package main

import (
	"context"
	"encoding/json"
	"flag"
	"fmt"
	"os"
	"os/signal"
	"path/filepath"
	"strings"
	"syscall"

	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/agent"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/collectors"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/config"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/logging"
	"github.com/shivam199428/PCWatch/pcwatch-agent/internal/service"
)

func main() {
	configPath := flag.String("config", config.DefaultConfigPath, "Path to agent JSON configuration")
	baseDir := flag.String("base-dir", config.DefaultBaseDir, "Base directory when using default configuration")
	serverURL := flag.String("server", "", "PCWatch backend HTTPS URL (for enroll)")
	enrollToken := flag.String("token", "", "One-time or multi-use enrollment token (for enroll)")
	enrollTokenFile := flag.String("token-file", "", "Path to file containing enrollment token (preferred over -token to avoid process CLI exposure)")
	caCertPath := flag.String("ca-cert", "", "Optional PEM CA certificate path for internal TLS")
	flag.Parse()

	subcmd := "run"
	if flag.NArg() > 0 {
		subcmd = flag.Arg(0)
	}

	if subcmd == "version" {
		fmt.Println(config.DefaultAgentVersion)
		return
	}

	cfg, err := loadConfigOrDefault(*configPath, *baseDir)
	if err != nil {
		fmt.Fprintf(os.Stderr, "configuration error: %v\n", err)
		os.Exit(1)
	}
	if *caCertPath != "" {
		cfg.CACertPath = *caCertPath
	}
	if *serverURL != "" {
		cfg.ServerURL = *serverURL
		if err := cfg.Validate(); err != nil {
			fmt.Fprintf(os.Stderr, "configuration error: %v\n", err)
			os.Exit(1)
		}
	}

	if subcmd == "validate-config" {
		fmt.Println("configuration valid")
		return
	}

	isService, err := service.IsServiceMode()
	if err != nil {
		fmt.Fprintf(os.Stderr, "detect service mode: %v\n", err)
		os.Exit(1)
	}

	logger, closer, err := logging.NewLogger(cfg.LogDir, cfg.MaxLogSizeMB, cfg.MaxLogBackups, !isService)
	if err != nil {
		fmt.Fprintf(os.Stderr, "initialize logger: %v\n", err)
		os.Exit(1)
	}
	defer closer.Close()

	collector := collectors.NewPlatformCollector()
	ag, err := agent.New(cfg, collector, logger)
	if err != nil {
		logger.Error("failed to initialize agent", "error", err.Error())
		os.Exit(1)
	}

	if subcmd == "enroll" {
		tok := strings.TrimSpace(*enrollToken)
		if tok == "" && *enrollTokenFile != "" {
			raw, err := os.ReadFile(*enrollTokenFile)
			if err != nil {
				fmt.Fprintf(os.Stderr, "failed to read token-file: %v\n", err)
				os.Exit(1)
			}
			tok = strings.TrimSpace(string(raw))
		}
		if cfg.ServerURL == "" || tok == "" {
			fmt.Fprintln(os.Stderr, "enroll requires --server https://... and --token-file <path> (or --token pcw_enr_...)")
			os.Exit(1)
		}
		ctx, cancel := context.WithTimeout(context.Background(), cfg.CollectionTimeout*2)
		defer cancel()
		resp, err := ag.Enroll(ctx, cfg.ServerURL, tok)
		if err != nil {
			fmt.Fprintf(os.Stderr, "enrollment failed: %v\n", err)
			os.Exit(1)
		}
		if err := config.SaveToFile(*configPath, cfg); err != nil {
			logger.Warn("failed to save updated config file", "error", err.Error())
		}
		fmt.Printf("enrolled: agentId=%s pcId=%s status=%s\n", resp.AgentID, resp.PcID, resp.EnrollmentStatus)
		return
	}

	if subcmd == "collect-once" {
		ctx, cancel := context.WithTimeout(context.Background(), cfg.CollectionTimeout)
		defer cancel()
		snap, err := ag.CollectOnce(ctx)
		if err != nil {
			fmt.Fprintf(os.Stderr, "collection failed: %v\n", err)
			os.Exit(1)
		}
		enc := json.NewEncoder(os.Stdout)
		enc.SetIndent("", "  ")
		_ = enc.Encode(snap)
		return
	}

	ctx, stop := signal.NotifyContext(context.Background(), os.Interrupt, syscall.SIGTERM)
	defer stop()
	if err := service.RunAgent(ctx, ag, logger, isService); err != nil {
		logger.Error("agent exited with error", "error", err.Error())
		os.Exit(1)
	}
}

func loadConfigOrDefault(path, baseDir string) (config.Config, error) {
	if _, err := os.Stat(path); err == nil {
		return config.LoadFromFile(path)
	} else if !os.IsNotExist(err) {
		return config.Config{}, err
	}
	cfg := config.DefaultConfig(filepath.Clean(baseDir))
	return cfg, cfg.Validate()
}
