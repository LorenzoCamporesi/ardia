package routes

import (
	"encoding/json"
	"errors"
	"io"
	"mime"
	"net/http"
	"strconv"
	"strings"

	"github.com/LorenzoCamporesi/ardia/apps/sync/models"
	"github.com/LorenzoCamporesi/ardia/apps/sync/services"
	"go.laravel.com/config"
	"go.laravel.com/middleware"
	"go.laravel.com/routing"
	"go.laravel.com/web"
)

const maxBody = 1500 << 10

func API(router *routing.Router, _ *config.Config, registrationEnabled bool) {
	v1 := router.Prefix("/v1").Limits(web.Limits{Body: maxBody, Uploads: maxBody}).Middleware(middleware.ThrottlePerMinute(300).WithBucket("orlo-api"))
	if registrationEnabled {
		v1.Limits(web.Limits{Body: 1024, Uploads: 1024}).Middleware(middleware.ThrottlePerMinute(6).WithBucket("orlo-account-register")).Post("/accounts/register", func(r *web.Request) *web.Response {
			var in struct {
				DeviceName string `json:"device_name"`
			}
			if err := decode(r, &in, 1024); err != nil {
				return response(0, nil, err)
			}
			out, err := services.Register(r, bearer(r), in.DeviceName)
			return response(http.StatusCreated, out, err)
		})
	}

	v1.Get("/devices", func(r *web.Request) *web.Response {
		out, err := services.Devices(r, bearer(r))
		return response(http.StatusOK, map[string]any{"devices": out}, err)
	})
	v1.Delete("/devices/{device}", func(r *web.Request) *web.Response {
		epoch, err := services.Revoke(r, bearer(r), r.PathValue("device"))
		return response(http.StatusOK, map[string]int64{"key_epoch": epoch}, err)
	})
	v1.Post("/sync/push", func(r *web.Request) *web.Response {
		var in struct {
			Events []models.Event `json:"events"`
		}
		if err := decode(r, &in, maxBody); err != nil {
			return response(0, nil, err)
		}
		out, err := services.Push(r, bearer(r), in.Events)
		return response(http.StatusOK, map[string]any{"receipts": out}, err)
	})
	v1.Get("/sync/pull", func(r *web.Request) *web.Response {
		after, a := intQuery(r, "after", 0)
		limit, b := intQuery(r, "limit", int64(services.MaxBatch))
		if !a || !b || limit < 1 || limit > services.MaxBatch {
			return response(0, nil, services.ErrInvalid)
		}
		out, err := services.Pull(r, bearer(r), after, int(limit))
		return response(http.StatusOK, out, err)
	})
	v1.Limits(web.Limits{Body: 1024, Uploads: 1024}).Middleware(middleware.ThrottlePerMinute(10).WithBucket("orlo-pair-create")).Post("/pairings", func(r *web.Request) *web.Response {
		if r.ContentLength != 0 {
			return response(0, nil, services.ErrInvalid)
		}
		out, err := services.CreatePairing(r)
		return response(http.StatusCreated, out, err)
	})
	v1.Get("/pairings/{pairing}/frames", func(r *web.Request) *web.Response {
		after, ok := intQuery(r, "after", 0)
		if !ok || after < 0 || after > 12 {
			return response(0, nil, services.ErrInvalid)
		}
		out, err := services.ReadFrames(r, r.PathValue("pairing"), bearer(r), int(after))
		return response(http.StatusOK, map[string]any{"frames": out}, err)
	})
	v1.Limits(web.Limits{Body: 12000, Uploads: 12000}).Post("/pairings/{pairing}/frames", func(r *web.Request) *web.Response {
		var in models.Frame
		if err := decode(r, &in, 12000); err != nil {
			return response(0, nil, err)
		}
		err := services.WriteFrame(r, r.PathValue("pairing"), bearer(r), in)
		return response(http.StatusNoContent, nil, err)
	})
	v1.Limits(web.Limits{Body: 1024, Uploads: 1024}).Post("/pairings/{pairing}/approve", func(r *web.Request) *web.Response {
		var in struct {
			RoleToken   string `json:"role_token"`
			ClaimDigest string `json:"claim_digest"`
		}
		if err := decode(r, &in, 1024); err != nil {
			return response(0, nil, err)
		}
		epoch, err := services.Approve(r, bearer(r), r.PathValue("pairing"), in.RoleToken, in.ClaimDigest)
		return response(http.StatusOK, map[string]int64{"key_epoch": epoch}, err)
	})
	v1.Limits(web.Limits{Body: 2048, Uploads: 2048}).Post("/pairings/{pairing}/claim", func(r *web.Request) *web.Response {
		var in struct {
			ClaimSecret string `json:"claim_secret"`
			DeviceName  string `json:"device_name"`
			DeviceToken string `json:"device_token"`
		}
		if err := decode(r, &in, 2048); err != nil {
			return response(0, nil, err)
		}
		out, err := services.Claim(r, r.PathValue("pairing"), bearer(r), in.ClaimSecret, in.DeviceName, in.DeviceToken)
		return response(http.StatusCreated, out, err)
	})
}

func intQuery(r *web.Request, key string, fallback int64) (int64, bool) {
	v := r.URL.Query().Get(key)
	if v == "" {
		return fallback, true
	}
	n, err := strconv.ParseInt(v, 10, 64)
	return n, err == nil
}

func bearer(r *web.Request) string {
	scheme, value, ok := strings.Cut(r.Header.Get("Authorization"), " ")
	if !ok || !strings.EqualFold(scheme, "Bearer") {
		return ""
	}
	return value
}

func decode(r *web.Request, value any, limit int64) error {
	kind, _, err := mime.ParseMediaType(r.Header.Get("Content-Type"))
	if err != nil || kind != "application/json" || r.ContentLength > limit {
		return services.ErrInvalid
	}
	reader := &io.LimitedReader{R: r.Body, N: limit + 1}
	d := json.NewDecoder(reader)
	d.DisallowUnknownFields()
	if err := d.Decode(value); err != nil {
		return services.ErrInvalid
	}
	if err := d.Decode(new(any)); err != io.EOF || reader.N == 0 {
		return services.ErrInvalid
	}
	return nil
}

func response(status int, data any, err error) *web.Response {
	if err == nil {
		if status == http.StatusNoContent {
			return web.NoContent().WithHeader("Cache-Control", "no-store")
		}
		return web.JSON(data).WithStatus(status).WithHeader("Cache-Control", "no-store")
	}
	code := "internal_error"
	switch {
	case errors.Is(err, services.ErrInvalid):
		status, code = http.StatusBadRequest, "invalid_request"
	case errors.Is(err, services.ErrUnauthorized):
		status, code = http.StatusUnauthorized, "unauthorized"
	case errors.Is(err, services.ErrNotFound):
		status, code = http.StatusNotFound, "not_found"
	case errors.Is(err, services.ErrEpoch):
		status, code = http.StatusConflict, "key_epoch_mismatch"
	case errors.Is(err, services.ErrConflict):
		status, code = http.StatusConflict, "conflict"
	case errors.Is(err, services.ErrLimit):
		status, code = http.StatusTooManyRequests, "limit_reached"
	default:
		status = http.StatusInternalServerError
	}
	out := web.JSON(map[string]string{"error": code}).WithStatus(status).WithHeader("Cache-Control", "no-store")
	if status == http.StatusUnauthorized {
		out.WithHeader("WWW-Authenticate", "Bearer")
	}
	return out
}

func RenderError(r *web.Request, err error) *web.Response {
	if !strings.HasPrefix(r.URL.Path, "/api/") {
		return nil
	}
	status := web.StatusOf(err)
	code := "invalid_request"
	switch {
	case status == http.StatusNotFound:
		code = "not_found"
	case status == http.StatusTooManyRequests:
		code = "limit_reached"
	case status >= http.StatusInternalServerError:
		code = "internal_error"
	}
	return web.JSON(map[string]string{"error": code}).WithStatus(status).WithHeader("Cache-Control", "no-store")
}
