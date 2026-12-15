package main

import (
	"bytes"
	"encoding/json"
	"errors"
	"fmt"
	"go/ast"
	"go/importer"
	"go/parser"
	"go/token"
	"go/types"
	"io"
	"os"
	"os/exec"
	"path/filepath"
	"strings"
)

type goPackage struct {
	ImportPath      string
	Dir             string
	CompiledGoFiles []string
	Export          string
	Module          *struct{ Main bool }
}

func checkInferred() error {
	list := exec.Command("go", "list", "-compiled", "-export", "-test", "-deps",
		"-json=ImportPath,Dir,Export,CompiledGoFiles,Module", "./...")
	data, err := list.Output()
	if err != nil {
		return fmt.Errorf("list Go packages: %w", err)
	}
	decoder := json.NewDecoder(bytes.NewReader(data))
	exports := make(map[string]string)
	var packages []goPackage
	for {
		var pkg goPackage
		if err := decoder.Decode(&pkg); errors.Is(err, io.EOF) {
			break
		} else if err != nil {
			return err
		}
		if pkg.Export != "" {
			exports[pkg.ImportPath] = pkg.Export
		}
		if pkg.Module != nil && pkg.Module.Main && len(pkg.CompiledGoFiles) > 0 {
			packages = append(packages, pkg)
		}
	}
	if len(packages) == 0 {
		return errors.New("no Go packages")
	}
	files := token.NewFileSet()
	reader := importer.ForCompiler(files, "gc", func(path string) (io.ReadCloser, error) {
		return os.Open(exports[path])
	})
	for _, pkg := range packages {
		if err := pkg.check(files, reader); err != nil {
			return err
		}
	}
	return nil
}

func (pkg goPackage) check(files *token.FileSet, reader types.Importer) error {
	var sources []*ast.File
	for _, name := range pkg.CompiledGoFiles {
		if !filepath.IsAbs(name) {
			name = filepath.Join(pkg.Dir, name)
		}
		source, err := parser.ParseFile(files, name, nil, parser.SkipObjectResolution)
		if err != nil {
			return err
		}
		sources = append(sources, source)
	}
	config := types.Config{Importer: reader}
	info := types.Info{Defs: make(map[*ast.Ident]types.Object)}
	path, _, _ := strings.Cut(pkg.ImportPath, " [")
	if _, err := config.Check(path, files, sources, &info); err != nil {
		return err
	}
	for name, object := range info.Defs {
		variable, ok := object.(*types.Var)
		if !ok || variable == nil || name.Name == "_" {
			continue
		}
		pos := files.Position(name.Pos())
		if filepath.Dir(pos.Filename) == pkg.Dir && untypedValue(variable.Type()) {
			return fmt.Errorf("%s: %s has untyped interface value", pos, name.Name)
		}
	}
	return nil
}

func untypedValue(t types.Type) bool {
	switch value := types.Unalias(t).(type) {
	case *types.Array:
		return untypedValue(value.Elem())
	case *types.Slice:
		return untypedValue(value.Elem())
	case *types.Map:
		return untypedValue(value.Key()) || untypedValue(value.Elem())
	case *types.Pointer:
		return untypedValue(value.Elem())
	case *types.Chan:
		return untypedValue(value.Elem())
	default:
		iface, ok := t.Underlying().(*types.Interface)
		return ok && iface.Empty()
	}
}
