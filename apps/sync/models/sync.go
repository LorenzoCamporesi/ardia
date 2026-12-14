package models

import "time"

type Device struct {
	ID        string     `json:"id"`
	Name      string     `json:"name"`
	CreatedAt time.Time  `json:"created_at"`
	RevokedAt *time.Time `json:"revoked_at,omitempty"`
}

type Credential struct {
	AccountID string `json:"account_id"`
	DeviceID  string `json:"device_id"`
	Token     string `json:"token,omitempty"`
	KeyEpoch  int64  `json:"key_epoch"`
}

type Event struct {
	ID         string `json:"id"`
	DeviceID   string `json:"device_id,omitempty"`
	Cursor     int64  `json:"cursor,omitempty"`
	KeyEpoch   int64  `json:"key_epoch"`
	Ciphertext []byte `json:"ciphertext"`
}

type EventPage struct {
	Events   []Event `json:"events"`
	Cursor   int64   `json:"cursor"`
	More     bool    `json:"more"`
	KeyEpoch int64   `json:"key_epoch"`
}

type Receipt struct {
	ID     string `json:"id"`
	Cursor int64  `json:"cursor"`
}

type Pairing struct {
	ID           string    `json:"id"`
	DesktopToken string    `json:"desktop_token"`
	PhoneToken   string    `json:"phone_token"`
	ExpiresAt    time.Time `json:"expires_at"`
}

type Frame struct {
	Sequence int    `json:"sequence"`
	Body     []byte `json:"body"`
}
