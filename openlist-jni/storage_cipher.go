package main

import (
	"context"
	"crypto/aes"
	"crypto/cipher"
	"encoding/base64"
	"errors"
	"reflect"
	"strings"

	"github.com/OpenListTeam/OpenList/v4/internal/db"
	"github.com/OpenListTeam/OpenList/v4/internal/model"
	"gorm.io/gorm"
	"gorm.io/gorm/schema"
)

const storagePrefix = "lv1:"

type storageCipher struct{ cipher.AEAD }

func (s storageCipher) encrypt(value string) string {
	// NewGCMWithRandomNonce prepends a fresh nonce to the ciphertext.
	data := s.Seal(nil, nil, []byte(value), nil)
	return storagePrefix + base64.StdEncoding.EncodeToString(data)
}

func (s storageCipher) decrypt(value string) (string, error) {
	encoded, ok := strings.CutPrefix(value, storagePrefix)
	if !ok {
		return "", errors.New("unencrypted drive settings")
	}
	data, err := base64.StdEncoding.DecodeString(encoded)
	if err != nil {
		return "", err
	}
	plain, err := s.Open(nil, nil, data, nil)
	if err != nil {
		return "", errors.New("cannot decrypt drive settings")
	}
	return string(plain), nil
}

func (s storageCipher) Value(_ context.Context, _ *schema.Field, _ reflect.Value, value any) (any, error) {
	return s.encrypt(value.(string)), nil
}

func (s storageCipher) Scan(ctx context.Context, field *schema.Field, dst reflect.Value, value any) error {
	var encoded string
	switch v := value.(type) {
	case string:
		encoded = v
	case []byte:
		encoded = string(v)
	default:
		return errors.New("invalid drive settings")
	}
	plain, err := s.decrypt(encoded)
	if err != nil {
		return err
	}
	return field.Set(ctx, dst, plain)
}

func registerStorageCipher(key string) (storageCipher, error) {
	raw, err := base64.StdEncoding.DecodeString(key)
	if err != nil || len(raw) != 32 {
		return storageCipher{}, errors.New("invalid storage key")
	}
	block, err := aes.NewCipher(raw)
	if err != nil {
		return storageCipher{}, err
	}
	aead, err := cipher.NewGCMWithRandomNonce(block)
	if err != nil {
		return storageCipher{}, err
	}
	s := storageCipher{aead}
	schema.RegisterSerializer("lvstorage", s)
	return s, nil
}

func (s storageCipher) migrate() error {
	database := db.GetDb()
	// Read raw columns so legacy plaintext never reaches the encrypted serializer.
	migrated := false
	err := database.Transaction(func(tx *gorm.DB) error {
		var rows []struct {
			ID       uint
			Addition string
		}
		if err := tx.Model(&model.Storage{}).Select("id", "addition").Find(&rows).Error; err != nil {
			return err
		}
		for _, row := range rows {
			if strings.HasPrefix(row.Addition, storagePrefix) {
				if _, err := s.decrypt(row.Addition); err != nil {
					return err
				}
				continue
			}
			if !migrated {
				// Scrub freed SQLite cells on this transaction's connection.
				if err := tx.Exec("PRAGMA secure_delete=ON").Error; err != nil {
					return err
				}
				migrated = true
			}
			if err := tx.Model(&model.Storage{}).Where("id = ?", row.ID).UpdateColumn("addition", gorm.Expr("?", s.encrypt(row.Addition))).Error; err != nil {
				return err
			}
		}
		return nil
	})
	if err != nil || !migrated {
		return err
	}
	return database.Exec("PRAGMA wal_checkpoint(TRUNCATE)").Error
}
