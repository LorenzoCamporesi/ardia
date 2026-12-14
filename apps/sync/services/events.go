package services

import (
	"bytes"
	"context"
	"database/sql"
	"errors"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"go.laravel.com/db"
)

const (
	MaxBatch      = 16
	MaxCiphertext = 65536
	maxEvents     = 50000
)

func Push(ctx context.Context, token string, batch []models.Event) ([]models.Receipt, error) {
	if len(batch) < 1 || len(batch) > MaxBatch {
		return nil, ErrInvalid
	}
	for _, e := range batch {
		if !Identifier(e.ID) || e.DeviceID != "" || e.Cursor != 0 || e.KeyEpoch < 1 || len(e.Ciphertext) < 16 || len(e.Ciphertext) > MaxCiphertext {
			return nil, ErrInvalid
		}
	}
	return withMember(ctx, token, func(ctx context.Context, m Member) ([]models.Receipt, error) {
		out := make([]models.Receipt, 0, len(batch))
		cursor := m.Cursor
		for _, e := range batch {
			ack, err := appendEvent(ctx, m, &cursor, e)
			if err != nil {
				return nil, err
			}
			out = append(out, ack)
		}
		if cursor == m.Cursor {
			return out, nil
		}
		_, err := db.Exec(ctx, "UPDATE orlo_accounts SET cursor=$1 WHERE id=$2", cursor, m.Account)
		return out, err
	})
}

func appendEvent(ctx context.Context, m Member, cursor *int64, e models.Event) (models.Receipt, error) {
	ack := models.Receipt{ID: e.ID}
	var device string
	var epoch int64
	var ciphertext []byte
	err := OneRow(ctx, "SELECT cursor,device_id,key_epoch,ciphertext FROM orlo_sync_events WHERE account_id=$1 AND event_id=$2", m.Account, e.ID).Scan(&ack.Cursor, &device, &epoch, &ciphertext)
	if err == nil {
		if device != m.Device || epoch != e.KeyEpoch || !bytes.Equal(ciphertext, e.Ciphertext) {
			return ack, ErrConflict
		}
		return ack, nil
	}
	if !errors.Is(err, sql.ErrNoRows) {
		return ack, err
	}
	if e.KeyEpoch != m.Epoch {
		return ack, ErrEpoch
	}
	if *cursor >= maxEvents {
		return ack, ErrLimit
	}
	*cursor += 1
	ack.Cursor = *cursor
	_, err = db.Exec(ctx, "INSERT INTO orlo_sync_events (account_id,device_id,cursor,event_id,key_epoch,ciphertext) VALUES ($1,$2,$3,$4,$5,$6)", m.Account, m.Device, ack.Cursor, e.ID, e.KeyEpoch, e.Ciphertext)
	return ack, err
}

func Pull(ctx context.Context, token string, after int64, limit int) (models.EventPage, error) {
	if after < 0 || limit < 1 || limit > MaxBatch {
		return models.EventPage{}, ErrInvalid
	}
	return withMember(ctx, token, func(ctx context.Context, m Member) (models.EventPage, error) {
		out := models.EventPage{Events: []models.Event{}, Cursor: after, KeyEpoch: m.Epoch}
		if after > m.Cursor {
			return out, ErrConflict
		}
		rows, err := db.From(ctx).QueryContext(ctx, "SELECT event_id,device_id,cursor,key_epoch,ciphertext FROM orlo_sync_events WHERE account_id=$1 AND cursor>$2 ORDER BY cursor LIMIT $3", m.Account, after, limit)
		if err != nil {
			return out, err
		}
		defer rows.Close()
		for rows.Next() {
			var e models.Event
			if err := rows.Scan(&e.ID, &e.DeviceID, &e.Cursor, &e.KeyEpoch, &e.Ciphertext); err != nil {
				return out, err
			}
			out.Events = append(out.Events, e)
			out.Cursor = e.Cursor
		}
		out.More = out.Cursor < m.Cursor
		return out, rows.Err()
	})
}
